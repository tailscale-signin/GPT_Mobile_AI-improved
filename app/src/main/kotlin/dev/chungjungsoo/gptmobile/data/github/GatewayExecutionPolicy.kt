package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.Serializable

/** Execution ownership never changes the selected inference profile, model or operation scope. */
@Serializable
enum class GatewayExecutionPolicy(val title: String, val description: String) {
    SELECTED_PROFILE("Selected profile", "Use the selected profile; eligible implementation tasks can run as saved Gateway jobs."),
    GATEWAY_PREFERRED("Gateway preferred", "Run repository reads, plans and implementation on the selected Gateway when supported. Keep the selected model."),
    GATEWAY_REQUIRED("Gateway required", "Require a saved Gateway job for repository work. Stop before dispatch when its exact route is unavailable.")
}

@Serializable
enum class FinalGitHubAnswerPolicy(val title: String, val description: String) {
    APPLICATION_REPORT("Verified report", "Publish the verified observations directly."),
    MODEL_SUMMARY("AI explanation", "Ask the selected model to explain the verified result; retain the report if generation is unavailable.")
}
