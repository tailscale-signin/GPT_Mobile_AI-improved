package dev.chungjungsoo.gptmobile.data.diagnostics
import kotlinx.serialization.json.JsonObject
class GitHubRunActivity {
    enum class Stop { FAILED_EVENT, UPSTREAM_EXCEPTION, MISSING_TERMINAL }
    fun snapshot(stop: Stop) = JsonObject(emptyMap())
    fun resultsRestored(n: Int) {}
    fun toolStarted() {}
    fun toolFinished() {}
    fun providerEvent() {}
}
object IssueReportIncidentCapsule {
    enum class ExceptionCaptureSite { AGENT_FAILED_EVENT }
    fun exceptionFields(error: Throwable, site: ExceptionCaptureSite) = JsonObject(emptyMap())
}
enum class OutputOrigin { SYSTEM_ERROR }
data class OutputLineage(val origin: OutputOrigin = OutputOrigin.SYSTEM_ERROR, val invocationId: String? = null)
