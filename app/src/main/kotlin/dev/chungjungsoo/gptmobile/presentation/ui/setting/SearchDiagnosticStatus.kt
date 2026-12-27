package dev.chungjungsoo.gptmobile.presentation.ui.setting

internal enum class SearchDiagnosticStatus(val label: String) {
    SETUP("Check setup, permissions or filter support"),
    AUTH("Check the API key or sign in again"),
    THROTTLED("Rate limited or cooling down"),
    EMPTY("Connected · no matching pages"),
    SUCCESS("Connected · sample result received"),
    TIMEOUT("Request timed out"),
    UNAVAILABLE("Provider unavailable or response unreadable");

    companion object {
        fun classify(code: String?, results: Int, failed: Boolean): SearchDiagnosticStatus = when (code?.lowercase()) {
            "authentication_failed", "auth_required", "unauthorized", "401", "403" -> AUTH
            "rate_limited", "provider_cooldown", "cooldown", "429" -> THROTTLED
            "timeout", "read_deadline", "network_timeout" -> TIMEOUT
            "empty", "empty_valid", "empty_budget" -> EMPTY
            "safe_search_unsupported", "policy_unsupported", "policy_changed", "denied", "invalid_request",
            "permission_denied", "permission_revoked", "tool_authority_changed", "access_blocked", "no_search_engines" -> SETUP
            "malformed_response", "parse_failed", "challenge", "unstructured", "unavailable" -> UNAVAILABLE
            else -> when {
                failed -> UNAVAILABLE
                results > 0 -> SUCCESS
                else -> EMPTY
            }
        }
    }
}
