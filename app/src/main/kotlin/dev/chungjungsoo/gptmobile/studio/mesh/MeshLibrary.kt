package dev.chungjungsoo.gptmobile.studio.mesh

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.work.WorkManager
import dev.chungjungsoo.gptmobile.studio.invalidateStudioMirror
import dev.chungjungsoo.gptmobile.studio.mirrorStudioRecord
import dev.chungjungsoo.gptmobile.studio.privateStudioCleanup
import dev.chungjungsoo.gptmobile.studio.readStudioRecord
import dev.chungjungsoo.gptmobile.studio.requireStudioSpace
import java.io.File
import java.io.InputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

internal const val WORK_KEY = "nexus-mesh-"
internal data class MeshInput(val path: String = "", val uri: Uri? = null)

internal fun copyBounded(input: InputStream, file: File, limit: Long) {
    file.outputStream().buffered().use { output ->
        val buffer = ByteArray(32768)
        var total = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            require(total <= limit) { "This file exceeds the 3D Studio size limit." }
            output.write(buffer, 0, n)
        }
        require(total > 0)
    }
}

internal fun stagePhoto(context: Context, photo: MeshInput, output: File, engine: MeshEngine? = null) {
    val router = engine?.takeIf { it.cloud && !it.tripo }
    val minSide = maxOf(128, router?.minImageSide ?: 128)
    val maxSide = minOf(1024, router?.maxImageSide ?: 1024)
    val source = photo.uri?.let { ImageDecoder.createSource(context.contentResolver, it) }
        ?: ImageDecoder.createSource(File(photo.path))
    val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        val size = info.size
        val ratio = minOf(1.0, maxSide.toDouble() / maxOf(size.width, size.height))
        val w = (size.width * ratio).toInt()
        val h = (size.height * ratio).toInt()
        require(minOf(w, h) >= minSide) { "3D · Use a reference at least $minSide pixels on each side after resizing to $maxSide pixels." }
        decoder.setTargetSize(w, h)
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }
    try {
        output.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        require(output.length() in 1..4L * 1024 * 1024) { "Reference exceeds 4 MB. Choose a smaller image." }
    } finally {
        bitmap.recycle()
    }
}

/** Records and bytes remain outside Android backups. Private sessions never write a journal. */
internal class MeshLibrary(private val root: File, val ephemeral: Boolean = false) {
    private val lock = Mutex()
    private val rows = MutableStateFlow<List<MeshRecord>>(emptyList())
    val records = rows.asStateFlow()
    private var loaded = false
    private val codec = Json {
        ignoreUnknownKeys = true
        // Preserve the original creation time even if the default clock value still matches.
        encodeDefaults = true
    }

    fun directory(id: String) = File(root, safeRemote(id, false))
    fun artifact(job: MeshRecord) = File(
        directory(job.id),
        job.file.also {
            require(it.matches(Regex("model[.](glb|png|blend|stl|fbx|zip|3mf|usdz)")))
        }
    )

    fun purgeInputs(row: MeshRecord) {
        if (row.phase !in setOf("queued", "unsent")) {
            for (i in 0..3) File(directory(row.id), "ref-$i").delete()
        }
    }

    /** Called once at startup before import, upload or download tasks can use this store. */
    internal fun recover(row: MeshRecord): MeshRecord {
        val dir = directory(row.id)
        require(row.refs in 0..4)
        val restored = when {
            row.phase in setOf("queued", "unsent") && (0 until row.refs).any { File(dir, "ref-$it").length() == 0L } ->
                row.copy(phase = "failed", status = "Input file missing. Select it again.")
            row.file.isNotEmpty() && !artifact(row).isFile -> {
                val remote = row.remote.isNotBlank() && row.engine != null
                row.copy(
                    phase = if (remote) "paused" else "failed",
                    file = "",
                    status = if (remote) "Local file missing. Resume to download again." else "Local file missing. Import the original again."
                )
            }
            else -> row
        }
        purgeInputs(restored)
        return restored
    }

    suspend fun load() = withContext(Dispatchers.IO) {
        lock.withLock { if (!loaded) readLibrary() }
    }

    /** Restoring one finished asset must not reclaim another worker's upload or open download. */
    suspend fun reload(ids: Set<String>) = withContext(Dispatchers.IO) {
        lock.withLock {
            check(!ephemeral)
            if (!loaded || ids.isEmpty()) return@withLock
            readLibrary(ids - rows.value.filter { it.active || it.canResume }.map { it.id }.toSet())
        }
    }

    private fun readLibrary(ids: Set<String>? = null) {
        if (!ephemeral) {
            val dirs = ids?.map(::directory) ?: root.listFiles().orEmpty().toList()
            val kept = if (ids == null) emptyList() else rows.value.filterNot { it.id in ids }
            val read = dirs.mapNotNull { dir ->
                if (!dir.isDirectory ||
                    runCatching { directory(dir.name) }.getOrNull() != dir ||
                    dir.canonicalFile != File(root.canonicalFile, dir.name)
                ) {
                    return@mapNotNull null
                }
                val row = File(dir, "asset.json").readStudioRecord { text ->
                    val saved = codec.decodeFromString<MeshRecord>(text)
                    require(dir == directory(saved.id))
                    if (ids == null) recover(saved) else saved
                }
                if (ids == null) {
                    // Only startup can safely reclaim files left by an interrupted worker.
                    dir.listFiles().orEmpty().forEach { file ->
                        if (file.name.startsWith("receiving.") || (row == null && file.name.startsWith("ref-"))) file.delete()
                    }
                }
                row ?: MeshRecord(
                    id = dir.name,
                    title = "Damaged item",
                    phase = "damaged",
                    status = "Open to recover files or remove this item.",
                    created = dir.lastModified()
                )
            }
            rows.value = (kept + read).sortedByDescending { it.created }
        }
        loaded = true
    }

    private fun save(row: MeshRecord) {
        if (!ephemeral) {
            val dir = directory(row.id)
            check(dir.isDirectory || dir.mkdirs())
            val file = File(dir, "asset.json")
            val data = codec.encodeToString(MeshRecord.serializer(), row).encodeToByteArray()
            require(data.size <= 1_048_576)
            val partial = File(dir, "asset.part")
            partial.outputStream().use { out ->
                out.write(data)
                out.fd.sync()
            }
            file.invalidateStudioMirror()
            check(partial.renameTo(file)) { "3D · Could not save the model record." }
            file.mirrorStudioRecord(data)
        }
        rows.value = (rows.value.filterNot { it.id == row.id } + row).sortedByDescending { it.created }
    }

    suspend fun insert(row: MeshRecord) = lock.withLock {
        check(loaded && rows.value.none { it.id == row.id })
        require(!ephemeral || row.engine == null)
        // Two tabs may finish staging the same image concurrently. Decide inside the journal lock.
        if (row.imageShortcut) {
            val source = row.tripoSources.single()
            check(rows.value.none { it.converting(source) }) { "3D · This image already has a 3D job. Open it to check progress." }
        }
        save(row)
    }

    suspend fun change(id: String, action: (MeshRecord) -> MeshRecord): MeshRecord = lock.withLock {
        val old = requireNotNull(rows.value.find { it.id == id })
        action(old).also {
            require(it.id == id)
            if (it != old) save(it)
        }
    }

    /** Serialize local job checkpoints and frame insertion against chat deletion and restore. */
    internal suspend fun <T> withLinkSource(source: MeshRecord, action: () -> T): T = lock.withLock {
        require(loaded && !ephemeral && source in rows.value && source.phase == "done" && source.file == "model.glb")
        require(artifact(source).isFile)
        action()
    }

    internal suspend fun attachLinkFrame(source: MeshRecord, child: MeshRecord, data: ByteArray) = withLinkSource(source) {
        require(child.parent == source.id && child.id != source.id && child.phase == "done" && child.file == "model.png")
        require(child.roomId == source.roomId && child.roomCreated == source.roomCreated && child.engine == null)
        val existing = rows.value.singleOrNull { it.id == child.id }
        if (existing != null) {
            check(existing.parent == source.id && existing.receipt == child.receipt && artifact(existing).isFile)
            return@withLinkSource
        }
        requireStudioSpace(root, data.size.toLong(), mesh = true)
        val dir = directory(child.id)
        check(dir.mkdir())
        try {
            artifact(child).outputStream().use { output ->
                output.write(data)
                output.fd.sync()
            }
            save(child)
        } catch (failure: Exception) {
            dir.deleteRecursively()
            throw failure
        }
    }

    suspend fun remove(id: String) = lock.withLock {
        check(directory(id).deleteRecursively())
        rows.value = rows.value.filterNot { it.id == id }
    }

    suspend fun clearPrivate() = lock.withLock {
        require(ephemeral)
        root.deleteRecursively()
        rows.value = emptyList()
    }

    companion object {
        private val stores = mutableMapOf<File, MeshLibrary>()

        @Synchronized
        fun open(context: Context): MeshLibrary {
            val dir = File(context.noBackupFilesDir, "3d-studio")
            return stores.getOrPut(dir) { MeshLibrary(dir) }
        }

        @Synchronized
        fun privateSession(context: Context): MeshLibrary {
            val dir = File(context.cacheDir, "mesh-private")
            privateStudioCleanup.run(context.cacheDir)
            return MeshLibrary(File(dir, UUID.randomUUID().toString()), true)
        }

        suspend fun erase(context: Context, roomId: Int): Boolean = withContext(Dispatchers.IO) {
            if (roomId <= 0 || !File(context.noBackupFilesDir, "3d-studio").exists()) return@withContext true
            val store = open(context)
            store.load()
            var success = true
            store.records.value.filter { it.roomId == roomId }.forEach { job ->
                try {
                    WorkManager.getInstance(context).cancelUniqueWork(WORK_KEY + job.id)
                    store.remove(job.id)
                } catch (cancel: kotlinx.coroutines.CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    success = false
                }
            }
            success
        }
    }
}
