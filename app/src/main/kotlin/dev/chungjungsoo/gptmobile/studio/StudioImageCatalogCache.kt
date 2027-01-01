package dev.chungjungsoo.gptmobile.studio

import android.util.AtomicFile
import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Last-known metadata is for browsing only. It cannot authorize a render or a price. */
internal class StudioImageCatalogCache(private val directory: File) {
    @Serializable
    internal data class Snapshot(val observedAt: Long, val models: List<StudioModel>)

    private val json = Json { ignoreUnknownKeys = true }

    private fun file(authority: String): AtomicFile {
        require(authority.isNotBlank())
        val key = MessageDigest.getInstance("SHA-256").digest(authority.encodeToByteArray())
            .joinToString("") { "%02x".format(it) }
        return AtomicFile(File(directory, "$key.json"))
    }

    @Synchronized
    fun save(authority: String, models: List<StudioModel>, now: Long = System.currentTimeMillis()) {
        if (models.isEmpty()) return
        runCatching {
            directory.mkdirs()
            val snapshot = Snapshot(now, models.filter { it.route == StudioRoute.OPENROUTER }.take(512))
            val bytes = json.encodeToString(Snapshot.serializer(), snapshot).encodeToByteArray()
            require(bytes.size <= MAX_BYTES)
            val destination = file(authority)
            val stream = destination.startWrite()
            try {
                stream.write(bytes)
                destination.finishWrite(stream)
            } catch (failure: Exception) {
                destination.failWrite(stream)
                throw failure
            }
            directory.listFiles().orEmpty().filter { it.extension == "json" }
                .sortedByDescending { it.lastModified() }.drop(12).forEach { AtomicFile(it).delete() }
        }
    }

    @Synchronized
    fun stale(authority: String, now: Long = System.currentTimeMillis()): List<StudioModel> = runCatching {
        val snapshot = file(authority).openRead().use {
            require(it.channel.size() <= MAX_BYTES)
            json.decodeFromString(Snapshot.serializer(), it.readBytes().decodeToString())
        }
        staleModels(snapshot, now)
    }.getOrDefault(emptyList())

    companion object {
        private const val MAX_BYTES = 2 * 1024 * 1024
        private const val MAX_AGE_MS = 7 * 24 * 60 * 60 * 1000L

        internal fun staleModels(snapshot: Snapshot, now: Long): List<StudioModel> {
            if (snapshot.observedAt <= 0 || snapshot.observedAt > now || now - snapshot.observedAt > MAX_AGE_MS) return emptyList()
            return snapshot.models.take(512).filter { it.route == StudioRoute.OPENROUTER && routerModelId.matches(it.id) }
                .map { it.copy(unavailableReason = "Saved catalog · refresh before generating") }
        }
    }
}
