package dev.chungjungsoo.gptmobile.data.photos

import android.util.Log
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Photos from answers, in the app's private storage. Gallery apps, other apps and backups never see them.
 *
 * Each photo stays for 24 hours so a recent chat opens quickly. After that the message holds only its address,
 * and opening the message loads the photo again. A favourite reply owns separate copies until it loses its star
 * or its chat is deleted.
 *
 * Files live in one folder per chat: `recent/<photo>` and `kept/<message>/<photo>`.
 */
internal class SavedPhotos(
    noBackupDir: File,
    private val scope: CoroutineScope,
    private val favorites: suspend () -> List<Int>,
    private val reply: suspend (Int) -> MessageV2?,
    private val download: suspend (hit: PhotoHit, chatId: Int?) -> ByteArray?,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val root = File(noBackupDir, FOLDER)
    private val changes = Mutex()
    private val downloads = Semaphore(4)

    // A hero, its thumbnail and the viewer can all open the same preview before the first read finishes.
    // Keep the lock count bounded even when a restored archive has thousands of different photos.
    private val reloads = Array(32) { Mutex() }

    /** The answer never waits for the disk. A photo that cannot be stored still has its address. */
    fun remember(chatId: Int, key: String, bytes: ByteArray) {
        if (chatId <= 0 || !valid(key)) return
        inBackground { write(File(chat(chatId), "$RECENT/$key"), bytes) }
    }

    suspend fun load(hit: PhotoHit, chatId: Int?): ByteArray? {
        val key = hit.previewId
        if (!valid(key)) return null
        return withContext(Dispatchers.IO) {
            reloads[(key.hashCode() and Int.MAX_VALUE) % reloads.size].withLock {
                PhotoPreviewCache.get(key) ?: (stored(key) ?: fetch(hit, chatId))?.also { PhotoPreviewCache.put(key, it) }
            }
        }
    }

    fun favoriteChanged(messageId: Int) = inBackground { sync(messageId) }

    /** Reads the saved star instead of trusting the caller, so quick taps settle on the final choice. */
    suspend fun sync(messageId: Int) = withContext(Dispatchers.IO) {
        changes.withLock {
            val message = reply(messageId)
            if (message?.isFavorite == true) keep(message) else folders(messageId).forEach { it.deleteRecursively() }
        }
    }

    /** Finishes downloads that failed earlier and removes copies whose reply was edited, deleted or restored over. */
    suspend fun reconcile() = withContext(Dispatchers.IO) {
        changes.withLock {
            prune()
            val wanted = favorites().toSet()
            keptFolders().filter { it.name.toIntOrNull() !in wanted }.forEach { it.deleteRecursively() }
            for (id in wanted) {
                val message = reply(id)
                if (message?.isFavorite == true) keep(message) else folders(id).forEach { it.deleteRecursively() }
            }
        }
    }

    suspend fun maintain() {
        guarded { reconcile() }
        while (scope.isActive) {
            delay(60 * 60 * 1000L)
            guarded { withContext(Dispatchers.IO) { prune() } }
        }
    }

    @Synchronized fun prune() {
        for (chat in root.listFiles().orEmpty()) {
            File(chat, RECENT).listFiles().orEmpty().filterNot(::fresh).forEach { it.delete() }
            // delete() only removes a folder that is already empty.
            File(chat, RECENT).delete()
            File(chat, KEPT).delete()
            chat.delete()
        }
    }

    private suspend fun keep(message: MessageV2) {
        val folder = File(chat(message.chatId), "$KEPT/${message.id}")
        val photos = message.photos()
        // A restored conversation can reuse a message number that belonged to another chat.
        folders(message.id).filter { it != folder }.forEach { it.deleteRecursively() }
        folder.listFiles().orEmpty().filter { it.name !in photos }.forEach { it.delete() }
        for ((key, hit) in photos) {
            val copy = File(folder, key)
            if (copy.isFile) continue
            val bytes = load(hit, message.chatId) ?: continue
            write(copy, bytes)
        }
        // The chat can be deleted, or the star removed, during a slow download.
        if (reply(message.id)?.isFavorite != true) folder.deleteRecursively()
    }

    private suspend fun fetch(hit: PhotoHit, chatId: Int?): ByteArray? {
        if (hit.thumbnail.isBlank()) return null
        return downloads.withPermit {
            PhotoPreviewCache.get(hit.previewId) ?: download(hit, chatId)?.takeIf { usable(it) }
        }
    }

    /** A copied chat shares photo names with its source, so any chat's copy will do. */
    private fun stored(key: String): ByteArray? {
        for (chat in root.listFiles().orEmpty()) {
            val recent = File(chat, "$RECENT/$key")
            if (fresh(recent)) readPreview(recent)?.let { return it }
            for (folder in File(chat, KEPT).listFiles().orEmpty()) {
                readPreview(File(folder, key))?.let { return it }
            }
        }
        return null
    }

    // A partial or damaged file must not poison the memory cache or mask a good favourite copy.
    private fun readPreview(file: File): ByteArray? {
        if (!file.isFile || file.length() !in 1L..MAX_PREVIEW.toLong()) return null
        return try {
            file.readBytes().takeIf { usable(it) }
        } catch (_: IOException) {
            null
        }
    }

    private fun usable(bytes: ByteArray) = bytes.size in 1..MAX_PREVIEW &&
        decodePreview(bytes, PhotoDetail.THUMBNAIL)?.also { it.recycle() } != null

    // A clock that moved backwards must not keep a photo past its day.
    private fun fresh(file: File) = clock() - file.lastModified() in -CLOCK_SLACK until DAY

    @Synchronized private fun write(target: File, bytes: ByteArray) {
        val folder = requireNotNull(target.parentFile)
        if (!folder.isDirectory && !folder.mkdirs() && !folder.isDirectory) throw IOException("Photo folder unavailable")
        val partial = File.createTempFile("photo", ".part", folder)
        try {
            partial.writeBytes(bytes)
            partial.setLastModified(clock())
            if (!partial.renameTo(target)) throw IOException("Photo could not be stored")
        } finally {
            partial.delete()
        }
    }

    private fun chat(id: Int) = File(root, id.toString())

    private fun keptFolders() = root.listFiles().orEmpty().flatMap { File(it, KEPT).listFiles().orEmpty().toList() }

    private fun folders(messageId: Int) = keptFolders().filter { it.name == messageId.toString() }

    private fun inBackground(work: suspend () -> Unit) {
        scope.launch(Dispatchers.IO) { guarded(work) }
    }

    private suspend fun guarded(work: suspend () -> Unit) {
        try {
            work()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w("SavedPhotos", "Photo storage is unavailable. ${error.javaClass.simpleName}")
        }
    }

    companion object {
        private const val FOLDER = "answer-photos-v1"
        private const val RECENT = "recent"
        private const val KEPT = "kept"
        private const val DAY = 24 * 60 * 60 * 1000L
        private const val CLOCK_SLACK = 60 * 1000L

        /** The name becomes a file name, and restored messages can contain anything. */
        private val name = Regex("[A-Za-z0-9_-]{43}")

        /** Absent in tests and helper processes, where photos stay in memory. */
        @Volatile var shared: SavedPhotos? = null

        private fun valid(key: String) = name.matches(key)

        private fun MessageV2.photos(): Map<String, PhotoHit> = (timeline + revisions.flatMap { it.timeline })
            .flatMap { it.photoGroups }
            .flatMap { it.photos }
            .filter { valid(it.previewId) }
            .associateBy { it.previewId }

        /** Removes the photos of a deleted or temporary chat, including those of its favourites. */
        fun deleteChat(noBackupDir: File, chatId: Int): Boolean {
            val folder = File(noBackupDir, "$FOLDER/$chatId")
            return !folder.exists() || folder.deleteRecursively()
        }
    }
}

/** The same switches that allow a new photo search, and never from the phone for a chat its Gateway serves. */
internal fun AppFeatureSettings.allowsPhotoReload(chatId: Int?): Boolean =
    isToolPluginEnabled(ToolPluginId.WEB_ACCESS) &&
        pluginExecution[ToolPluginId.WEB_SEARCH]?.freePhotoSearch != false &&
        (chatId == null || chatId !in gatewayExclusiveChats && chatId !in conversationGateway)
