package dev.chungjungsoo.gptmobile.data.github

/** Only these bounded evidence transforms can use a separately approved reporting profile. */
internal object GitHubReportingProfile {
    const val CLAIMS = "github-claim-extraction"
    const val SUMMARY = "github-progress-summary"

    fun supports(role: String): Boolean = role == CLAIMS || role == SUMMARY

    fun engineeringCandidate(model: String): Boolean =
        model.lowercase() in setOf("openai/gpt-5.6", "gpt-5.6", "anthropic/claude-sonnet-5", "claude-sonnet-5")

    fun granted(
        role: String,
        configured: String?,
        consent: String?,
        dispatchAllowed: Boolean,
        remoteAllowed: Boolean,
        batchMode: Boolean,
        model: String
    ): Boolean = supports(role) &&
        !configured.isNullOrBlank() &&
        consent == configured &&
        dispatchAllowed &&
        remoteAllowed &&
        !batchMode &&
        model == "openai/gpt-5.6-luna"
}
