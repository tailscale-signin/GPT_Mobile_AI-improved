package dev.chungjungsoo.gptmobile.data.privacy

import java.io.File
import kotlinx.coroutines.CancellationException

/** The marker records intent only. Room remains authoritative after process death or rollback. */
internal class PendingMediaDeletion(root: File) {
    private val directory = File(root, "pending-media-deletion-v1")

    fun prepare(chatId: Int) {
        require(chatId > 0)
        check(directory.isDirectory || directory.mkdirs())
        val marker = File(directory, chatId.toString())
        check(marker.createNewFile() || marker.isFile)
    }

    suspend fun drain(
        stillExists: suspend (Int) -> Boolean,
        erase: suspend (Int) -> Boolean
    ): Int {
        var failures = 0
        for (marker in directory.listFiles().orEmpty()) {
            val id = marker.name.toIntOrNull()?.takeIf { it > 0 } ?: continue
            try {
                // A surviving (including a restored or reused) chat wins over stale cleanup.
                if (!(stillExists(id) || erase(id)) || !marker.delete()) failures++
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                failures++
            }
        }
        return failures
    }
}
