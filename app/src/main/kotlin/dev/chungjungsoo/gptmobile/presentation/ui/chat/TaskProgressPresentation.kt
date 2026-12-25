package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.ProviderWaitKind
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus

internal val LocalTaskWaitKind = androidx.compose.runtime.staticCompositionLocalOf<ProviderWaitKind?> { null }

/** Presentation of retained execution state, never an inference from answer text or tool results. */
internal data class TaskProgressPresentation(
    val headline: String,
    val detail: String? = null,
    val working: Boolean = false,
    val needsAttention: Boolean = false,
    val showCollapsed: Boolean = false
)

internal fun taskProgressPresentation(status: String?, active: Boolean, hasError: Boolean = false, @Suppress("UNUSED_PARAMETER") waitKind: ProviderWaitKind? = null): TaskProgressPresentation = when {
    status == AgentRunStatus.WAITING_MEMORY -> TaskProgressPresentation("Waiting for available memory", "Saved work will resume when the app has enough memory. Completed tool results remain available.", showCollapsed = true)
    status == AgentRunStatus.WAITING_FOR_APPROVAL -> TaskProgressPresentation("Waiting for your choice", "The accepted work is paused until you respond.", showCollapsed = true)
    // Retry timing and connection state are rendered in the response preview.
    status == AgentRunStatus.WAITING_PROVIDER_LIMIT -> TaskProgressPresentation("")
    status == AgentRunStatus.WAITING_REMOTE_JOB -> TaskProgressPresentation("Waiting for the remote job", "Check the saved job before sending another request.", showCollapsed = true)
    status == AgentRunStatus.QUEUED && active -> TaskProgressPresentation("Queued", "Waiting for execution to start.", showCollapsed = true)
    // A conversation can still be loading while its retained attempt has settled.
    active && status !in AgentRunStatus.terminal -> TaskProgressPresentation("", working = true)
    status == AgentRunStatus.FAILED -> TaskProgressPresentation("The response needs attention", "Check the last recorded step before starting another request.", needsAttention = true, showCollapsed = true)
    status == AgentRunStatus.INTERRUPTED -> TaskProgressPresentation("Work interrupted", "Review the last saved step before continuing.", needsAttention = true, showCollapsed = true)
    status == AgentRunStatus.PARTIAL -> TaskProgressPresentation("Partially completed", "Review the available findings and check which requirements remain open.", needsAttention = true, showCollapsed = true)
    status == AgentRunStatus.EVIDENCE_MISSING -> TaskProgressPresentation("Verification incomplete", "The recorded work does not yet establish every requested result.", needsAttention = true, showCollapsed = true)
    status == AgentRunStatus.BLOCKED -> TaskProgressPresentation("Unable to complete", "Some steps could not be finished. Review the available results before trying again.", needsAttention = true, showCollapsed = true)
    status == AgentRunStatus.CANCELED -> TaskProgressPresentation("Work stopped", "Earlier results remain available. No continuation is implied.", showCollapsed = true)
    hasError -> TaskProgressPresentation("The response needs attention", "Review the saved activity before continuing.", needsAttention = true, showCollapsed = true)
    status == AgentRunStatus.COMPLETED -> TaskProgressPresentation("Response finished")
    status in setOf(AgentRunStatus.RUNNING, AgentRunStatus.QUEUED) -> TaskProgressPresentation("No active execution observed", "The last saved state was ${status?.lowercase()}. Review the recovery controls before restarting.", needsAttention = true, showCollapsed = true)
    else -> TaskProgressPresentation("Saved activity", "An execution outcome was not recorded.")
}
