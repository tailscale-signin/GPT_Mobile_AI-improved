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
    val favoritesOnly: Boolean = false
) {
    init {
        require(fileCount >= 0 && expandedBytes >= 0L && skippedChatCount >= 0)
        require(sourceSha256.matches(Regex("[a-f0-9]{64}")))
    }

    fun selectedSections(selection: CompleteBackupSelection): Set<CompleteBackupSection> =
        selection.normalized().sections.intersect(available.sections)
}
