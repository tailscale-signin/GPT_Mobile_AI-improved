package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus

/** Presentation of retained execution state, never an inference from answer text or tool results. */
internal data class TaskProgressPresentation(
    val headline: String,
    val detail: String? = null,
    val working: Boolean = false,
    val needsAttention: Boolean = false,
    val showCollapsed: Boolean = false
)

internal fun taskProgressPresentation(status: String?, active: Boolean, hasError: Boolean = false): TaskProgressPresentation = when {
    status == AgentRunStatus.WAITING_FOR_APPROVAL -> TaskProgressPresentation("Waiting for your choice", "The accepted work is paused until you respond.", showCollapsed = true)
    status == AgentRunStatus.WAITING_PROVIDER_LIMIT -> TaskProgressPresentation("Waiting for the provider", "The saved wait and retry controls show when this request can continue.", showCollapsed = true)
    status == AgentRunStatus.WAITING_REMOTE_JOB -> TaskProgressPresentation("Waiting for the remote job", "Check the saved job before sending another request.", showCollapsed = true)
    active -> TaskProgressPresentation("Work in progress", working = true, showCollapsed = true)
    hasError || status == AgentRunStatus.FAILED -> TaskProgressPresentation("The response needs attention", "Review the failure and recovery action below. Earlier activity remains available.", needsAttention = true, showCollapsed = true)
    status == AgentRunStatus.INTERRUPTED -> TaskProgressPresentation("Work interrupted", "Saved progress is retained. Use the available recovery action to continue.", needsAttention = true, showCollapsed = true)
    status == AgentRunStatus.PARTIAL -> TaskProgressPresentation("Partially completed", "Some work remains. Review the saved findings and the available next action.", needsAttention = true, showCollapsed = true)
    status == AgentRunStatus.EVIDENCE_MISSING -> TaskProgressPresentation("Verification incomplete", "The recorded work does not yet establish every requested result.", needsAttention = true, showCollapsed = true)
    status == AgentRunStatus.BLOCKED -> TaskProgressPresentation("Work is blocked", "Resolve the reported requirement before starting another attempt.", needsAttention = true, showCollapsed = true)
    status == AgentRunStatus.CANCELED -> TaskProgressPresentation("Work stopped", "Earlier results remain available. No continuation is implied.", showCollapsed = true)
    status == AgentRunStatus.COMPLETED -> TaskProgressPresentation("Response finished")
    status in setOf(AgentRunStatus.RUNNING, AgentRunStatus.QUEUED) -> TaskProgressPresentation("No active execution observed", "The last saved state was ${status?.lowercase()}. Review the recovery controls before restarting.", needsAttention = true, showCollapsed = true)
    else -> TaskProgressPresentation("Saved activity", "An execution outcome was not recorded.")
}
