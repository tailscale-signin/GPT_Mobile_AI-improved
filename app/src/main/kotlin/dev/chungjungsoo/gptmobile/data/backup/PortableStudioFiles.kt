package dev.chungjungsoo.gptmobile.data.backup

import dev.chungjungsoo.gptmobile.data.conversation.ResponseHighlightStore
import dev.chungjungsoo.gptmobile.studio.StudioJob
import dev.chungjungsoo.gptmobile.studio.StudioStage
import dev.chungjungsoo.gptmobile.studio.invalidateStudioMirror
import dev.chungjungsoo.gptmobile.studio.mesh.MeshRecord
import dev.chungjungsoo.gptmobile.studio.mirrorStudioRecord
import java.io.File
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** The encrypted archive carries finished outputs only. No private cache, upload, key binding or work request can resume. */
internal object PortableStudioFiles {
    const val PREFIX = "internal/saved-media/"
    private const val IMAGES = "image-studio/library"
    private const val MODELS = "3d-studio"
    private const val MARKS = "response-highlights-v1"
    private const val UUID = "[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}"
    private val imagePath = Regex("$IMAGES/$UUID/(job[.]json|$UUID[.](png|jpg|webp))")
    private val modelPath = Regex("$MODELS/$UUID/(asset[.]json|model[.](glb|png|blend|stl|fbx|zip|3mf|usdz))")
    private val inkPath = Regex("$MARKS/[1-9][0-9]{0,9}/([a-zA-Z0-9_-]{43}/)?[a-zA-Z0-9_-]{43}")
    private val codec = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun section(path: String): CompleteBackupSection? {
        if (!path.startsWith(PREFIX)) return null
        val relative = path.removePrefix(PREFIX)
        return when {
            imagePath.matches(relative) -> CompleteBackupSection.STUDIO_IMAGES
            modelPath.matches(relative) -> CompleteBackupSection.STUDIO_MODELS
            inkPath.matches(relative) -> CompleteBackupSection.REPLY_HIGHLIGHTS
            else -> error("Invalid media backup entry.")
        }
    }

    fun target(root: File, path: String): File {
        requireNotNull(section(path))
        return File(root.canonicalFile, path.removePrefix(PREFIX)).also { require(it.canonicalFile == it.absoluteFile) }
    }

    private fun File.checked(limit: Long): File {
        require(isFile && canonicalFile == absoluteFile && length() in 1L..limit) { "A saved item is missing or damaged." }
        return this
    }

    // Use the same allow-list and owner checks in both directions. Rebuild absolute paths only on this device.
    private fun record(
        path: String,
        manifest: File,
        rooms: Map<Int, Long>,
        destination: File?,
        include: (String, Long) -> File
    ): String? {
        val dir = path.substringBeforeLast('/')
        val id = dir.substringAfterLast('/')
        fun owns(roomId: Int, created: Long) = (roomId == 0 && created == 0L) || (roomId > 0 && rooms[roomId] == created)
        val text = manifest.checked(1_048_576).readText()
        return when (section(path)) {
            CompleteBackupSection.STUDIO_IMAGES -> {
                val job = codec.decodeFromString<StudioJob>(text)
                if (job.stage != StudioStage.COMPLETE || job.images.isEmpty() || !owns(job.roomId, job.roomCreated)) return null
                require(job.id == id && job.images.map { it.id }.distinct().size == job.images.size)
                val request = job.request.copy(references = emptyList(), mask = null)
                val images = job.images.map { image ->
                    require(image.jobId == id && image.roomId == job.roomId)
                    val name = File(image.path).name
                    require(name.substringBefore('.') == image.id && imagePath.matches("$IMAGES/$id/$name") && name != "job.json")
                    val key = "$dir/$name"
                    val source = include(key, 96L * 1024 * 1024)
                    require(image.sizeBytes == source.length())
                    image.copy(path = if (destination == null) name else target(destination, key).path, request = request)
                }
                codec.encodeToString(job.copy(images = images, request = request, remoteId = null, preview = null))
            }
            CompleteBackupSection.STUDIO_MODELS -> {
                val row = codec.decodeFromString<MeshRecord>(text)
                if (row.phase != "done" || !owns(row.roomId, row.roomCreated) || row.tripoSources.any { !owns(it.roomId, it.roomCreated) }) return null
                require(row.id == id && row.file.startsWith("model.") && '/' !in row.file && modelPath.matches("$MODELS/$id/${row.file}"))
                include("$dir/${row.file}", 96L * 1024 * 1024)
                codec.encodeToString(
                    row.copy(engine = null, remote = "", parent = "", refs = 0, tripoKeyBinding = "", tripoSources = emptyList(), tripoViews = emptyList())
                )
            }
            else -> error("Invalid Studio manifest.")
        }
    }

    fun snapshot(root: File, work: File, selected: CompleteBackupSelection, rooms: Map<Int, Long>): Map<String, File> = buildMap {
        fun save(path: String, data: String) {
            val copy = File(work, path)
            check(copy.parentFile!!.isDirectory || copy.parentFile!!.mkdirs())
            copy.writeText(data)
            put(path, copy.checked(1_048_576))
        }
        for ((folder, name) in listOf(IMAGES to "job.json", MODELS to "asset.json")) {
            val type = if (folder == IMAGES) CompleteBackupSection.STUDIO_IMAGES else CompleteBackupSection.STUDIO_MODELS
            if (!selected.includes(type)) continue
            for (dir in File(root, folder).listFiles().orEmpty()) {
                val path = "$PREFIX$folder/${dir.name}/$name"
                if (!dir.isDirectory || !dir.name.matches(Regex(UUID))) continue
                val manifest = target(root, path)
                if (!manifest.isFile) continue
                val data = record(path, manifest, rooms, null) { key, limit ->
                    target(root, key).checked(limit).also { put(key, it) }
                } ?: continue
                save(path, data)
            }
        }
        if (selected.includes(CompleteBackupSection.REPLY_HIGHLIGHTS)) {
            val base = File(root, MARKS)
            for (dir in base.listFiles().orEmpty().filter { it.name.toIntOrNull() in rooms }) {
                dir.walkTopDown().maxDepth(2).onEnter { it.absoluteFile == it.canonicalFile }.filter { it.isFile }.forEach { file ->
                    val relative = file.relativeTo(root).invariantSeparatorsPath
                    if (inkPath.matches(relative)) {
                        ResponseHighlightStore.validateFile(file.checked(1_048_576))
                        put(PREFIX + relative, file)
                    }
                }
            }
        }
    }

    /** Existing paid jobs are the only way to retrieve a future remote result. Never replace one. */
    private fun requireReplaceable(path: String, destination: File) {
        val current = target(destination, path)
        val copy = File(current.parentFile, current.name + ".safe")
        val existing = if (current.isFile) current else copy.takeIf { it.isFile } ?: return
        val text = existing.checked(1_048_576).readText()
        val finished = when (section(path)) {
            CompleteBackupSection.STUDIO_IMAGES -> codec.decodeFromString<StudioJob>(text).stage == StudioStage.COMPLETE
            CompleteBackupSection.STUDIO_MODELS -> codec.decodeFromString<MeshRecord>(text).phase == "done"
            else -> false
        }
        require(finished) { "A local Studio job still needs attention. Skip that backup section or finish the job first." }
    }

    /** Refresh only committed manifests. Other folders can contain live uploads or downloads. */
    fun restoredIds(paths: Set<String>, type: CompleteBackupSection): Set<String> = paths.asSequence()
        .filter { it.endsWith(".json") && section(it) == type }
        .map { it.substringBeforeLast('/').substringAfterLast('/') }
        .toSet()

    fun refreshMirrors(destination: File, paths: Set<String>) {
        paths.filter { section(it) != null && it.endsWith(".json") }.forEach { path ->
            val file = target(destination, path)
            file.invalidateStudioMirror()
            file.mirrorStudioRecord(file.checked(1_048_576).readBytes())
        }
    }

    fun prepare(staging: File, destination: File, paths: Set<String>, rooms: Map<Int, Long>) {
        val media = paths.filterTo(linkedSetOf()) { section(it) != null }
        val validated = mutableSetOf<String>()
        for (path in media) {
            val file = File(staging, path)
            if (section(path) == CompleteBackupSection.REPLY_HIGHLIGHTS) {
                require(path.removePrefix("$PREFIX$MARKS/").substringBefore('/').toInt() in rooms)
                ResponseHighlightStore.validateFile(file.checked(1_048_576))
                validated += path
            } else if (path.endsWith(".json")) {
                requireReplaceable(path, destination)
                val data = requireNotNull(
                    record(path, file, rooms, destination) { key, limit ->
                        require(key in media && validated.add(key))
                        File(staging, key).checked(limit)
                    }
                )
                file.writeText(data)
                file.checked(1_048_576)
                validated += path
            }
        }
        require(validated == media) { "Unreferenced Studio outputs in this backup." }
    }
}
