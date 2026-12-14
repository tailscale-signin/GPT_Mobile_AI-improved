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

internal fun taskProgressPresentation(status: String?, active: Boolean, hasError: Boolean = false, waitKind: ProviderWaitKind? = null): TaskProgressPresentation = when {
    status == AgentRunStatus.WAITING_MEMORY -> TaskProgressPresentation("Waiting for available memory", "Saved work will resume when the app has enough memory. Completed tool results remain available.", showCollapsed = true)
    status == AgentRunStatus.WAITING_FOR_APPROVAL -> TaskProgressPresentation("Waiting for your choice", "The accepted work is paused until you respond.", showCollapsed = true)
    status == AgentRunStatus.WAITING_PROVIDER_LIMIT && waitKind == ProviderWaitKind.GITHUB_TRANSPORT -> TaskProgressPresentation("Waiting for the GitHub connection", "The saved read will resume after its transport wait within the accepted task deadline.", showCollapsed = true)
    status == AgentRunStatus.WAITING_PROVIDER_LIMIT && waitKind == ProviderWaitKind.GATEWAY_CAPABILITY -> TaskProgressPresentation("Waiting for the Gateway", "Work is saved. Fresh capabilities and the original authority must be verified before inference is sent.", showCollapsed = true)
    status == AgentRunStatus.WAITING_PROVIDER_LIMIT && waitKind == ProviderWaitKind.PROVIDER -> TaskProgressPresentation("Waiting for the provider", "The saved wait and retry controls show when this request can continue.", showCollapsed = true)
    status == AgentRunStatus.WAITING_PROVIDER_LIMIT -> TaskProgressPresentation("Waiting to resume", "The saved wait and retry controls show when this work can continue.", showCollapsed = true)
    status == AgentRunStatus.WAITING_REMOTE_JOB -> TaskProgressPresentation("Waiting for the remote job", "Check the saved job before sending another request.", showCollapsed = true)
    status == AgentRunStatus.QUEUED && active -> TaskProgressPresentation("Queued", "Waiting for execution to start.", showCollapsed = true)
    // A conversation can still be loading while its retained attempt has settled.
    active && status !in AgentRunStatus.terminal -> TaskProgressPresentation("Work in progress", working = true, showCollapsed = true)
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
