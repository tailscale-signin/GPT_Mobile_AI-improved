package dev.chungjungsoo.gptmobile.presentation.ui.workspace

import dev.chungjungsoo.gptmobile.data.agent.ProviderWaitDeadline
import dev.chungjungsoo.gptmobile.data.agent.ProviderWaitOwnerState
import dev.chungjungsoo.gptmobile.data.agent.ProviderWaitOwnership
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus

internal enum class GitHubRecoveryOwner { NONE, ANDROID_SCHEDULER, USER, UNCONFIRMED }

internal data class GitHubTaskRecoveryStatus(
    val title: String,
    val detail: String,
    val owner: GitHubRecoveryOwner,
    val nextRequirement: String?
) {
    val automaticResume: Boolean get() = owner == GitHubRecoveryOwner.ANDROID_SCHEDULER

    companion object {
        /** A saved deadline or historical enqueue receipt alone cannot establish a live wake owner. */
        fun project(
            run: AgentRun,
            snapshot: GitHubWorkflowSnapshot,
            deadline: ProviderWaitDeadline?,
            observedOwner: ProviderWaitOwnership?
        ): GitHubTaskRecoveryStatus {
            val next = snapshot.criteria.firstOrNull { it.status != GitHubAcceptanceStatus.PASS }?.requirement
            fun status(title: String, detail: String, owner: GitHubRecoveryOwner) = GitHubTaskRecoveryStatus(title, detail, owner, next)
            if (snapshot.reconciliationRequired) return status("Review the saved operation", "Its outcome is still unconfirmed. Check it before continuing this task.", GitHubRecoveryOwner.USER)
            if (snapshot.approvalRequired || snapshot.effectiveRecoveryAction == "WAITING_FOR_APPROVAL") return status("Your decision is needed", "The saved proposal is waiting for your approval.", GitHubRecoveryOwner.USER)
            if (run.status == AgentRunStatus.CANCELED) return status("Task stopped", "Completed work is saved. Nothing will resume automatically.", GitHubRecoveryOwner.NONE)
            if (snapshot.evidenceComplete == false) return status("Check the saved evidence", "Some saved evidence is unavailable. Review the recorded blocker before continuing this task.", GitHubRecoveryOwner.USER)
            if (snapshot.acceptance == GitHubAcceptanceStatus.PASS && run.status == AgentRunStatus.COMPLETED) return status("Task verified", "The requested work and its saved evidence are complete.", GitHubRecoveryOwner.NONE)
            val wait = GitHubWorkflowPrerequisites.providerDeadline(run, deadline, snapshot.effectiveRecoveryAction)
            if (wait != null && snapshot.providerRetrySchedulable) {
                return when (observedOwner?.takeIf { it.matches(wait) }?.state) {
                    ProviderWaitOwnerState.ENQUEUED -> status("Resume is scheduled", "Android will check this saved task after the service wait ends and a connection is available. Current settings and remaining allowance are checked before it continues.", GitHubRecoveryOwner.ANDROID_SCHEDULER)
                    ProviderWaitOwnerState.RUNNING -> status("Resume check is active", "Android is checking saved tasks for this service. This task can continue only after its own wait ends and its current settings and allowance are checked.", GitHubRecoveryOwner.ANDROID_SCHEDULER)
                    ProviderWaitOwnerState.BLOCKED -> status("Resume is waiting", "Android has retained this recovery behind other scheduled work. The saved task and its completed steps remain available.", GitHubRecoveryOwner.ANDROID_SCHEDULER)
                    ProviderWaitOwnerState.NOT_SCHEDULED -> status("Schedule this saved task", "The task is saved, but Android has no active recovery scheduled. Use Schedule resume to restore its existing wait.", GitHubRecoveryOwner.USER)
                    else -> status("Automatic resume is unconfirmed", "The task is saved. Use Schedule resume to confirm its existing wait with Android.", GitHubRecoveryOwner.UNCONFIRMED)
                }
            }
            if (run.status in setOf(AgentRunStatus.RUNNING, AgentRunStatus.QUEUED)) return status("Last saved status: ${run.status.lowercase()}", "The task's progress is saved. A live runner has not been confirmed here; review the latest activity before starting more work.", GitHubRecoveryOwner.UNCONFIRMED)
            if (snapshot.recovery.isNotEmpty()) return status("Ready to continue", "Resume continues from the saved work after checking the current settings and available allowance.", GitHubRecoveryOwner.USER)
            if (snapshot.authorityReviewAvailable) return status("Review the task settings", "The profile or connection changed. Review those settings before continuing.", GitHubRecoveryOwner.USER)
            return status("A recovery step is needed", snapshot.recoveryExplanation, GitHubRecoveryOwner.USER)
        }
    }
}
