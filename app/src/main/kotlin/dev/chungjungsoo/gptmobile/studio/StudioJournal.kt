package dev.chungjungsoo.gptmobile.studio

import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
enum class StudioStage { QUEUED, RUNNING, COMPLETE, FAILED, STOPPED }

@Serializable
data class StudioJob(
    val id: String = UUID.randomUUID().toString(),
    val roomId: Int,
    val roomCreated: Long,
    val afterTurn: Int,
    val request: StudioRequest,
    val created: Long = System.currentTimeMillis(),
    val stage: StudioStage = StudioStage.QUEUED,
    val remoteId: String? = null,
    val status: String = "Queued",
    val percent: Int? = null,
    val eta: Int? = null,
    val preview: String? = null,
    val images: List<StudioImage> = emptyList()
) {
    val active get() = stage == StudioStage.QUEUED || stage == StudioStage.RUNNING
    val resumable get() = stage == StudioStage.QUEUED || remoteId != null || request.model.route == StudioRoute.DEVICE
}

/** One atomic manifest per job. Observers never see an unfinished image. Private sessions have no manifest. */
internal class StudioJournal(val root: File, val ephemeral: Boolean = false) {
    private val gate = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private val state = MutableStateFlow<List<StudioJob>>(emptyList())
    val jobs = state.asStateFlow()
    private var loaded = false

    fun directory(id: String): File {
        require(UUID.fromString(id).toString() == id)
        return File(root, id)
    }

    suspend fun load() = gate.withLock {
        if (loaded) return@withLock
        if (!ephemeral) {
            state.value = root.listFiles().orEmpty().mapNotNull { dir ->
                runCatching {
                    val file = File(dir, "job.json")
                    if (file.length() !in 1..1_048_576) return@runCatching null
                    val job = json.decodeFromString<StudioJob>(file.readText())
                    require(directory(job.id) == dir)
                    job.images.forEach { require(File(it.path).canonicalFile.parentFile == dir.canonicalFile) }
                    job
                }.getOrNull()
            }.sortedByDescending { it.created }
        }
        loaded = true
    }

    private fun write(job: StudioJob) {
        if (!ephemeral) {
            val dir = directory(job.id)
            check(dir.isDirectory || dir.mkdirs())
            val partial = File(dir, "manifest.part")
            val data = json.encodeToString(StudioJob.serializer(), job).toByteArray()
            require(data.size <= 1_048_576)
            partial.outputStream().use { out ->
                out.write(data)
                out.fd.sync()
            }
            check(partial.renameTo(File(dir, "job.json"))) { "Image history could not be saved." }
        }
        state.value = (state.value.filterNot { it.id == job.id } + job).sortedByDescending { it.created }
    }

    suspend fun add(job: StudioJob) = gate.withLock {
        check(loaded && state.value.none { it.id == job.id })
        check(state.value.count { it.active } < 8) { "Finish or cancel a render before starting another." }
        write(job)
    }

    suspend fun active(id: String, update: (StudioJob) -> StudioJob): StudioJob? = gate.withLock {
        val current = state.value.find { it.id == id && it.active } ?: return@withLock null
        val next = update(current)
        require(next.id == current.id && next.request == current.request)
        if (next != current) write(next)
        next
    }

    suspend fun update(image: StudioImage) = gate.withLock {
        val job = state.value.find { it.id == image.jobId } ?: return@withLock
        write(
            job.copy(
                images = job.images.map {
                    if (it.id == image.id) it.copy(favourite = image.favourite, collection = image.collection.trim().take(80)) else it
                }
            )
        )
    }

    suspend fun remove(id: String, imageId: String? = null) = gate.withLock {
        val job = state.value.find { it.id == id && !it.active } ?: return@withLock
        val keep = job.images.filter { imageId != null && it.id != imageId }
        if (keep.isEmpty()) {
            val dir = directory(id)
            check(!dir.exists() || dir.deleteRecursively()) { "Could not delete image files." }
            state.value = state.value - job
        } else {
            write(job.copy(images = keep))
            job.images.find { it.id == imageId }?.let { File(it.path).delete() }
        }
    }
}
