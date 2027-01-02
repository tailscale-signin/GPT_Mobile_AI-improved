package dev.chungjungsoo.gptmobile.presentation.ui.workspace

import dev.chungjungsoo.gptmobile.data.workspace.WorkspaceRecord

/** Select one run's current proof and its accepted contract, never another task's newer rows. */
internal data class GitHubWorkflowRecords(val verification: WorkspaceRecord?, val contract: WorkspaceRecord?) {
    companion object {
        fun select(records: List<WorkspaceRecord>, chatId: Int, runId: String): GitHubWorkflowRecords {
            val owned = records.filter { it.chatId == chatId && it.kind == "github_evidence" }
                .sortedWith(compareByDescending<WorkspaceRecord> { it.updatedAt }.thenByDescending { it.id })
            val current = owned.filter { it.runId == runId }
            val currentProof = current.firstOrNull { ":verification_current_" in it.id } ?: current.firstOrNull { ":verification_" in it.id }
            val inheritedContractId = currentProof?.id?.substringBefore(":verification_")?.plus(":task_contract")
            val contract = current.firstOrNull { it.id.endsWith(":task_contract") }
                ?: owned.firstOrNull { it.id == inheritedContractId }
            val prefix = contract?.id?.removeSuffix("task_contract")
            val verification = current.firstOrNull { ":verification_current_" in it.id && (prefix == null || it.id.startsWith(prefix)) }
                ?: current.firstOrNull { ":verification_" in it.id && (prefix == null || it.id.startsWith(prefix)) }
            return GitHubWorkflowRecords(verification, contract)
        }
    }
}
