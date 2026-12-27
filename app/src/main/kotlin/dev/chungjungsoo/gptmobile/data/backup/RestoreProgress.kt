package dev.chungjungsoo.gptmobile.data.backup

import kotlinx.coroutines.withTimeoutOrNull

/** Stages correspond to real restore operations, not estimated elapsed time. */
enum class RestorePhase(val label: String) {
    READING("Opening backup"),
    CONVERTING("Converting older backup"),
    DECRYPTING("Decrypting backup"),
    EXTRACTING("Extracting files"),
    VERIFYING("Checking backup data"),
    PREPARING("Preparing conversations"),
    WAITING("Waiting for the app database"),
    APPLYING("Restoring selected data"),
    FILES("Restoring selected files"),
    CREDENTIALS("Restoring saved credentials"),
    SETTINGS("Restoring preferences"),
    COMMITTING("Saving changes"),
    CLEANUP("Clearing recovery records"),
    ROLLING_BACK("Reverting incomplete restore"),
    RESEARCH("Restoring research & statistics"),
    FINALIZING("Finishing restore")
}

/** Byte progress is used for transfers. Database work has no reliable total. */
data class RestoreProgress(
    val phase: RestorePhase,
    val completedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val databaseCheckpoint: Long = 0L,
    val rowsCopied: Long = 0L,
    val messagesCleared: Long = 0L
) {
    val fraction: Float?
        get() = if (totalBytes > 0L) {
            (completedBytes.toDouble() / totalBytes).toFloat().coerceIn(0f, 1f)
        } else {
            null
        }
}

// Limit one suspendable store operation at a time. Never abandon a transaction
// in the background or race a timeout against Room committing the transaction.
internal suspend fun restoreStep(message: String, timeoutMs: Long = 90_000L, block: suspend () -> Unit) {
    val completed = withTimeoutOrNull(timeoutMs) {
        block()
        true
    }
    if (completed == null) throw RestoreStepTimeout(message)
}

/** Portable error category for diagnostics. Exception messages can contain paths or record fragments. */
enum class BackupFailure {
    ACCESS,
    ARCHIVE,
    AUTHENTICATION,
    STORAGE,
    DATABASE,
    FORMAT,
    IO,
    TIMEOUT,
    VALIDATION,
    OTHER
}

internal fun backupFailureKind(error: Exception): BackupFailure = when (error) {
    is java.io.FileNotFoundException, is SecurityException -> BackupFailure.ACCESS
    is java.io.EOFException, is java.util.zip.ZipException -> BackupFailure.ARCHIVE
    is javax.crypto.AEADBadTagException -> BackupFailure.AUTHENTICATION
    is android.database.sqlite.SQLiteFullException -> BackupFailure.STORAGE
    is android.database.sqlite.SQLiteException -> BackupFailure.DATABASE
    is kotlinx.serialization.SerializationException -> BackupFailure.FORMAT
    is java.net.SocketTimeoutException, is RestoreStepTimeout -> BackupFailure.TIMEOUT
    is java.io.IOException -> BackupFailure.IO
    is IllegalStateException, is IllegalArgumentException -> BackupFailure.VALIDATION
    else -> BackupFailure.OTHER
}

private class RestoreStepTimeout(message: String) : IllegalStateException(message)
