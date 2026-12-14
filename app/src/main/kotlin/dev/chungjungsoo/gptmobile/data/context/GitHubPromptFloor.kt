package dev.chungjungsoo.gptmobile.data.context

/** Owned instruction fallback; caller-owned profile/project/request text is never clipped. */
internal object GitHubPromptFloor {
    fun build(
        custom: String?,
        project: String,
        hasTools: Boolean,
        recoveryAction: String?,
        currentRequestInstruction: String,
        datasetInstruction: String
    ): String = buildString {
        append(LocalRequestPrompt.build(custom, project, hasTools, recoveryAction))
        if (currentRequestInstruction.isNotBlank()) append('\n').append(currentRequestInstruction)
        if (datasetInstruction.isNotBlank()) append('\n').append(datasetInstruction)
        if (hasTools) {
            append("\nUse only the admitted schemas and current authorization. Read pinned source before editing. ")
            append("Preserve issued continuation identities. Reconcile uncertain effects before retrying. ")
            append("Publication and administrative actions need accepted authority; saved jobs need verified endpoints. ")
            append("Only observed verification receipts establish completion; report remaining blockers.")
        }
    }
}
