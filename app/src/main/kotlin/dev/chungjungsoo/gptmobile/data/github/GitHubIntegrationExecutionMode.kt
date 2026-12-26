package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayExclusiveConnectionKey
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The accepted task owns participation. A profile preference cannot add or remove this requirement on resume. */
internal enum class GitHubIntegrationExecutionMode(val title: String, val description: String) {
    APPLICATION_CHECKS("Application checks", "The app runs the API checks and writes their report. The primary AI is not invoked; optional progress or explanations use the selected profile."),
    AI_ASSISTED("AI-assisted checks", "The app checks GitHub first. The selected AI then analyzes the results, including partial results, for up to 60 seconds and 768 tokens within the remaining budget. It may also rank reads once after repeated stalls. No other AI is substituted.");

    val marker: String get() = "GitHub integration execution: $name"

    /** The native LiteRT session still owns tools internally, even for an empty advertised catalog. */
    fun unavailableReason(profileType: ClientType?): String? = when {
        this == APPLICATION_CHECKS -> null
        profileType == null -> "Select an available AI profile before using AI-assisted checks."
        profileType == ClientType.LITERT_LM -> "AI-assisted checks are unavailable with the selected on-device LiteRT profile. Application checks remain available."
        else -> null
    }

    fun prompt(task: String): String = task.lineSequence().filterNot { it in entries.map { mode -> mode.marker } }.joinToString("\n") + "\n" + marker

    companion object {
        /** Only the new-workflow picker uses this default. A tool-only Gateway cannot opt a cloud AI into inference. */
        fun forNewWorkflow(profile: PlatformV2?, settings: AppFeatureSettings): GitHubIntegrationExecutionMode {
            if (profile == null || !GatewayChatProfilePolicy.configured(profile)) return APPLICATION_CHECKS
            val connection = gatewayExclusiveConnectionKey(profile.uid, profile.apiUrl)
            val selected = settings.githubProfileOverrides[profile.uid]?.engineeringGatewayProfileUid == profile.uid
            return if (selected || connection in settings.gatewayVerifiedConnections || connection in settings.gatewayExclusiveConnections || settings.localOnlyGatewayProfiles[profile.uid] == connection) {
                AI_ASSISTED
            } else {
                APPLICATION_CHECKS
            }
        }

        fun from(task: String): GitHubIntegrationExecutionMode {
            // A fenced example or quoted source cannot select the accepted execution mode.
            var fence: Char? = null
            val selected = task.lineSequence().mapNotNull { line ->
                val trimmed = line.trimStart()
                val marker = trimmed.take(3).takeIf { it == "```" || it == "~~~" }?.first()
                if (marker != null) {
                    if (fence == null) {
                        fence = marker
                    } else if (fence == marker) {
                        fence = null
                    }
                    null
                } else if (fence != null || line != line.trim() || trimmed.startsWith('>')) {
                    null
                } else {
                    entries.singleOrNull { it.marker == line }
                }
            }.toSet()
            return if (AI_ASSISTED in selected) AI_ASSISTED else APPLICATION_CHECKS
        }
    }
}

/** Model participation is a separate requirement, never evidence that an API check passed. */
internal object GitHubIntegrationParticipation {
    const val REQUIRED = "GITHUB_AI_PARTICIPATION_REQUIRED"

    fun verified(explanation: JsonObject?): Boolean {
        if (explanation == null || explanation["status"] !in setOf(JsonPrimitive("COMPLETE"), JsonPrimitive("REUSED"))) return false
        val invocation = (explanation["invocation_id"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() } ?: return false
        val execution = explanation["provider_execution"] as? JsonObject ?: return false
        return execution["schema"] == JsonPrimitive("github.selected-ai-participation.v1") &&
            execution["same_profile_verified"] == JsonPrimitive(true) &&
            execution["generation_completed"] == JsonPrimitive(true) &&
            execution["inference_observed"] == JsonPrimitive(true) &&
            execution["invocation_id"] == invocation &&
            GitHubFinalExplanationCheckpoint.validGatewayBinding(execution)
    }

    fun attach(mode: GitHubIntegrationExecutionMode, report: JsonObject, explanation: JsonObject? = null): JsonObject {
        val required = mode == GitHubIntegrationExecutionMode.AI_ASSISTED
        val fulfilled = verified(explanation)
        return JsonObject(
            report + buildJsonObject {
                put("integration_execution_mode", mode.name)
                put("primary_ai_invoked", false)
                put("ai_participation_required", required)
                put("ai_participation_verified", fulfilled)
                put(
                    "ai_participation_status",
                    if (fulfilled) {
                        "VERIFIED"
                    } else if (required) {
                        "REQUIRED_NOT_VERIFIED"
                    } else {
                        "NOT_REQUIRED"
                    }
                )
                if (required && !fulfilled) {
                    put("work_completion_verified", report["work_completion_verified"] ?: report["completion_verified"] ?: JsonPrimitive(false))
                    put("work_task_outcome", report["work_task_outcome"] ?: report["task_outcome"] ?: JsonPrimitive("PARTIAL"))
                    put("completion_verified", false)
                    put("partial", true)
                    put("resume_required", true)
                    if (report["task_outcome"] == JsonPrimitive("COMPLETED")) put("task_outcome", "PARTIAL")
                    if (report["verification_failure"] == null) put("verification_failure", REQUIRED)
                } else if (required && report["verification_failure"] == JsonPrimitive(REQUIRED)) {
                    // Restore only the work verdict that this gate itself withheld.
                    val complete = report["work_completion_verified"] == JsonPrimitive(true)
                    put("completion_verified", complete)
                    put("partial", !complete)
                    put("resume_required", !complete)
                    put("task_outcome", report["work_task_outcome"] ?: JsonPrimitive("PARTIAL"))
                }
            }
        ).let { value -> if (required && fulfilled && value["verification_failure"] == JsonPrimitive(REQUIRED)) JsonObject(value - "verification_failure") else value }
    }

    fun workForAnalysis(report: JsonObject): JsonObject {
        if (report["verification_failure"] != JsonPrimitive(REQUIRED)) return report
        val complete = report["work_completion_verified"] == JsonPrimitive(true)
        return JsonObject(
            (report - "verification_failure") + buildJsonObject {
                put("completion_verified", complete)
                put("partial", !complete)
                put("resume_required", !complete)
                put("task_outcome", report["work_task_outcome"] ?: JsonPrimitive("PARTIAL"))
            }
        )
    }

    fun notice(mode: GitHubIntegrationExecutionMode, explanation: JsonObject?): String = when {
        mode == GitHubIntegrationExecutionMode.APPLICATION_CHECKS -> "**Application checks.** The app selected and executed these API checks. Primary AI inference was not invoked; any AI explanation is identified separately.\n\n"

        verified(explanation) && explanation?.get("status") == JsonPrimitive("REUSED") -> "**AI-assisted checks.** The app reused the saved analysis from the selected AI. No new generation was needed for this explanation.\n\n"

        verified(explanation) -> {
            val proof = explanation?.get("provider_execution") as? JsonObject
            val origin = when {
                proof?.get("gateway_local_only") == JsonPrimitive(true) -> "The selected Gateway confirmed local model generation."
                proof?.get("gateway_local_backend") == JsonPrimitive(true) -> "The Gateway matched the selected model at a local endpoint. Where the model ran is unverified."
                proof?.get("gateway_local_backend") == JsonPrimitive(false) -> "The Gateway used a remote model endpoint."
                else -> "The selected AI completed the separate analysis."
            }
            "**AI-assisted checks.** The app ran the API checks. $origin The analysis cannot verify missing operations.\n\n"
        }

        explanation?.get("status") in setOf(JsonPrimitive("COMPLETE"), JsonPrimitive("REUSED")) -> "**AI-assisted checks incomplete.** An explanation is available, but the selected model's execution receipt could not be verified. Use Retry writing to request a new analysis.\n\n"

        else -> "**AI-assisted checks incomplete.** The app's observations are retained, but the required selected-profile analysis did not complete with verified inference evidence. No alternative profile was selected.\n\n"
    }
}
