package dev.chungjungsoo.gptmobile.data.preview

/** Plain reasons for recorded error codes. An unknown code never becomes an invented cause. */
internal object PreviewFailureText {
    fun explain(code: String?): String = when {
        code == null -> UNKNOWN
        code in reasons -> reasons.getValue(code)
        code.contains("TIMEOUT") -> "No answer arrived in time."
        code.contains("RATE_LIMIT") || code.contains("COOLDOWN") -> "The service limited further requests for now."
        code.contains("PERMISSION") || code.contains("FORBIDDEN") || code.contains("UNAUTHORIZED") -> "Access was refused."
        code.contains("NETWORK") || code.contains("CONNECTION") -> "The connection was lost."
        code.contains("BUDGET") || code.contains("LIMIT") -> "This step reached its allowance."
        else -> UNKNOWN
    }

    private const val UNKNOWN = "This step did not finish."
    private val reasons = mapOf(
        "NETWORK_TIMEOUT" to "The source did not answer in time.",
        "SOURCE_ACCESS_BLOCKED" to "The website refused access.",
        "SOURCE_PAYMENT_REQUIRED" to "The page requires payment.",
        "SOURCE_UNAVAILABLE" to "No source answered.",
        "SOURCE_COOLDOWN" to "The source is pausing after an earlier refusal.",
        "PARSING_ERROR" to "The reply could not be read.",
        "NOT_FOUND" to "The requested item was not found.",
        "INVALID_ARGUMENTS" to "The request needed corrected details, so it was not sent.",
        "TOOL_UNAVAILABLE" to "The tool was not available.",
        "GITHUB_TRANSIENT_NETWORK" to "The connection to GitHub was lost.",
        "GITHUB_LIVE_OBSERVATION_REQUIRED" to "GitHub's current state could not be confirmed.",
        "GITHUB_PR_HEAD_CHANGED" to "The pull request changed while it was being read.",
        "REPOSITORY_TARGET_UNVERIFIED" to "The repository was not selected, so nothing was sent.",
        "REPEAT_LIMIT" to "The same request had already been repeated too often."
    )
}
