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
enum class StudioStage { QUEUED, RUNNING, COMPLETE, FAILED, STOPPED, DAMAGED, PAUSED }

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
    val images: List<StudioImage> = emptyList(),
    val requestCostUsd: Double? = null
) {
    val active get() = stage == StudioStage.QUEUED || stage == StudioStage.RUNNING
    val resumable get() = stage == StudioStage.QUEUED || remoteId != null || request.model.route == StudioRoute.DEVICE
}

/** One atomic manifest per job. Observers never see an unfinished image. Private sessions have no manifest. */
internal class StudioJournal(val root: File, val ephemeral: Boolean = false) {
    private val executing = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    suspend fun singleExecution(id: String, execute: suspend () -> Boolean): Boolean {
        if (!executing.add(id)) return false
        return try {
            execute()
        } finally {
            executing.remove(id)
        }
    }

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
        if (!loaded) readLibrary()
    }

    /** A restore only replaces completed jobs. Other directories may still be staging inputs. */
    suspend fun reload(ids: Set<String>) = gate.withLock {
        check(!ephemeral)
        if (!loaded || ids.isEmpty()) return@withLock
        readLibrary(ids - state.value.filter { it.active || it.stage == StudioStage.PAUSED }.map { it.id }.toSet())
    }

    private fun readLibrary(ids: Set<String>? = null) {
        if (!ephemeral) {
            val dirs = ids?.map(::directory) ?: root.listFiles().orEmpty().toList()
            val kept = if (ids == null) emptyList() else state.value.filterNot { it.id in ids }
            val read = dirs.mapNotNull { dir ->
                if (!dir.isDirectory ||
                    runCatching { directory(dir.name) }.getOrNull() != dir ||
                    dir.canonicalFile != File(root.canonicalFile, dir.name)
                ) {
                    return@mapNotNull null
                }
                File(dir, "job.json").readStudioRecord { text ->
                    val job = json.decodeFromString<StudioJob>(text)
                    require(directory(job.id) == dir)
                    (job.request.references + listOfNotNull(job.request.mask, job.preview)).forEach {
                        require(File(it).canonicalFile.parentFile == dir.canonicalFile)
                    }
                    job.images.forEach { require(File(it.path).canonicalFile.parentFile == dir.canonicalFile) }
                    val readable = job.images.filter { it.sizeBytes > 0 && File(it.path).isFile && File(it.path).length() == it.sizeBytes }
                    when {
                        job.stage != StudioStage.COMPLETE -> job
                        readable.isEmpty() -> job.copy(stage = StudioStage.FAILED, images = emptyList(), status = "Saved image missing. Review the original request to try again.")
                        readable.size < job.images.size -> job.copy(images = readable, status = "Some saved images are missing.")
                        else -> job
                    }
                } ?: StudioJob(
                    id = dir.name,
                    roomId = 0,
                    roomCreated = 0,
                    afterTurn = 0,
                    created = dir.lastModified(),
                    stage = StudioStage.DAMAGED,
                    status = "Damaged item",
                    request = StudioRequest(StudioModel(StudioRoute.DEVICE, "damaged", ""), "")
                )
            }
            state.value = (kept + read).sortedByDescending { it.created }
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
            val record = File(dir, "job.json")
            record.invalidateStudioMirror()
            check(partial.renameTo(record)) { "Image history could not be saved." }
            record.mirrorStudioRecord(data)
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

    /** Never transition a remote job back to queued. This path can only poll an existing ID. */
    suspend fun resumeRemote(id: String): StudioJob = gate.withLock {
        val job = checkNotNull(state.value.singleOrNull { it.id == id && it.stage == StudioStage.PAUSED })
        check(!ephemeral && job.remoteId?.matches(studioJobId) == true && job.request.model.route != StudioRoute.DEVICE)
        check(state.value.count { it.active } < 8) { "Finish or cancel a render before resuming another." }
        job.copy(stage = StudioStage.RUNNING, status = "Reconnecting").also(::write)
    }

    suspend fun update(image: StudioImage) = gate.withLock {
        val job = state.value.find { it.id == image.jobId } ?: return@withLock
        write(
            job.copy(
                images = job.images.map {
                    if (it.id == image.id) it.copy(displayName = image.displayName.trim().take(100), favourite = image.favourite, collection = image.collection.trim().take(80)) else it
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
