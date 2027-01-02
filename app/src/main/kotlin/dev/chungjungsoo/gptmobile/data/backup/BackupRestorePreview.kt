package dev.chungjungsoo.gptmobile.data.backup

/** Only reviewable counts and section identities leave the temporary archive. */
data class BackupRestorePreview(
    val available: CompleteBackupSelection,
    val fileCount: Int,
    val expandedBytes: Long,
    val convertedLegacy: Boolean,
    val encrypted: Boolean,
    val sourceSha256: String,
    val skippedChatCount: Int = 0,
    val favoritesOnly: Boolean = false,
    val mediaBytes: Map<CompleteBackupSection, Long> = emptyMap(),
    /** Optional parts that would stay as they are on this device. */
    val notices: List<RestoreNotice> = emptyList()
) {
    init {
        require(fileCount >= 0 && expandedBytes >= 0L && skippedChatCount >= 0)
        require(sourceSha256.matches(Regex("[a-f0-9]{64}")))
    }

    fun selectedSections(selection: CompleteBackupSelection): Set<CompleteBackupSection> =
        selection.normalized().sections.intersect(available.sections)
}

/** This step runs only after Room and file replacement have committed. */
internal suspend fun researchRecoveryNotice(recover: suspend () -> Unit): String = try {
    recover()
    ""
} catch (cancel: kotlinx.coroutines.CancellationException) {
    throw cancel
} catch (_: Exception) {
    " Chats were saved. Research task recovery needs a retry. Keep this backup."
}
