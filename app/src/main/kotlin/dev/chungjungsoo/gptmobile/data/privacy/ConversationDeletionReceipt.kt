package dev.chungjungsoo.gptmobile.data.privacy

/** A local cleanup result. Export destinations and remote services remain independent owners. */
data class ConversationDeletionReceipt(
    val deletedConversations: Int,
    val removedOwnedFiles: Int = 0,
    val retainedSharedFiles: Int = 0,
    val retainedExternalFiles: Int = 0,
    val failedFileRemovals: Int = 0,
    val localCleanupObserved: Boolean = false,
    val savedMemoriesRetained: Boolean? = null
) {
    init {
        require(listOf(deletedConversations, removedOwnedFiles, retainedSharedFiles, retainedExternalFiles, failedFileRemovals).all { it >= 0 })
    }

    fun summary(): String = buildString {
        append("Deleted $deletedConversations conversations from this app.")
        if (localCleanupObserved) {
            append(" Local conversation records were removed. Related research and diagnostic cleanup was requested. Removed $removedOwnedFiles unshared attachment files.")
            if (retainedSharedFiles > 0) append(" Kept $retainedSharedFiles files still used by another conversation or draft.")
            if (retainedExternalFiles > 0) append(" Kept $retainedExternalFiles files outside app-owned storage.")
            if (failedFileRemovals > 0) append(" $failedFileRemovals app-owned files could not be removed; file cleanup is incomplete.")
        } else {
            append(" Detailed local file cleanup was not recorded.")
        }
        append(
            when (savedMemoriesRetained) {
                true -> " Saved memories were retained according to your Memory settings."
                false -> " Conversation-linked saved memories were removed."
                null -> " Saved memory removal was not confirmed."
            }
        )
        append(" Anonymous daily cost totals may remain. Exported files, backups and remote Gateway or provider records are retained separately; this action does not delete them.")
    }
}

internal const val CONVERSATION_DELETION_SCOPE = "This deletes local conversation records and requests cleanup of their app-owned evidence. Files used by another conversation are kept. Saved memories follow your Memory settings. Exported files, backups and remote Gateway or provider records must be deleted separately. Anonymous daily cost totals may remain."
