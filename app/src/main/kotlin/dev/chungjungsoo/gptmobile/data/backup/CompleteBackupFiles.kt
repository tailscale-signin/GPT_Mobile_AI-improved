package dev.chungjungsoo.gptmobile.data.backup

import android.util.AtomicFile
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal class CompleteBackupFiles(
    roots: Map<String, File>,
    private val pluginRoot: File? = null,
    private val transactionJournal: File? = null
) {
    private val roots = roots.mapValues { it.value.canonicalFile }
    private val excluded = setOf("datastore", "backup", "backups", "diagnostics", "amazon-product-media")

    fun collectGitHubDrafts(): Map<String, File> = buildMap {
        val root = pluginRoot?.let { File(it, "github-workspace-drafts") } ?: return@buildMap
        var total = 0L
        root.listFiles().orEmpty().filter { it.isFile && it.name.matches(Regex("[a-f0-9]{64}\\.draft")) }.forEach { file ->
            require(file.canonicalFile == file.absoluteFile && file.length() in 28..8L * 1024 * 1024) { "Invalid encrypted GitHub draft." }
            total += file.length()
            require(total <= 64L * 1024 * 1024) { "GitHub drafts exceed the backup budget." }
            put("internal/github-workspace-drafts/${file.name}", file)
        }
    }

    fun collectPlugins(): Map<String, File> = buildMap {
        val root = pluginRoot?.canonicalFile ?: return@buildMap
        val registry = File(root, "native-marketplace-v1.json")
        val packages = File(root, "optional_marketplace_v1").listFiles().orEmpty()
        (listOf(registry) + packages.filter { it.name.matches(Regex("[a-z0-9-]{1,64}\\.zip")) }).filter { it.isFile }.forEach { file ->
            require(file.canonicalFile == file.absoluteFile) { "Cannot back up a symbolic link." }
            put("internal/plugin-installations/${file.relativeTo(root).invariantSeparatorsPath}", file)
        }
    }

    fun collect(): MutableMap<String, File> = buildMap {
        roots.entries.distinctBy { it.value }.forEach { (name, root) ->
            root.walkTopDown().onEnter { it == root || (it.name !in excluded && !it.name.startsWith(".full-restore-")) }
                .onFail { _, error -> throw error }
                .filter { it.isFile && it.extension != "gptbackup" && !it.name.startsWith("tool-statistics-") }
                .forEach { file ->
                    require(file.canonicalFile == file.absoluteFile) { "Cannot back up a symbolic link." }
                    val path = "$name/${file.relativeTo(root).invariantSeparatorsPath}"
                    CompleteBackupArchive.validatePath(path)
                    put(path, file)
                }
        }
    }.toMutableMap()

    fun archivePath(path: String, sources: MutableMap<String, File>): String {
        if (path.isBlank()) return path
        val file = File(path).canonicalFile
        require(file.isFile) { "An attachment is missing. Remove the missing attachment before creating a complete backup." }
        return sources.entries.firstOrNull { it.value.canonicalFile == file }?.key ?: run {
            val name = "internal/attachments/${UUID.randomUUID()}"
            sources[name] = file
            name
        }
    }

    fun target(path: String): File {
        CompleteBackupArchive.validatePath(path)
        require(path != "database.sqlite")
        val relative = path.substringAfter('/')
        if (PortableStudioFiles.section(path) != null) return PortableStudioFiles.target(requireNotNull(pluginRoot), path)
        if (isGitHubDraftPath(path)) {
            val root = requireNotNull(pluginRoot) { "GitHub draft storage is unavailable." }.canonicalFile
            require(relative.matches(Regex("github-workspace-drafts/[a-f0-9]{64}\\.draft"))) { "Invalid GitHub draft path." }
            return File(root, relative).also {
                require(it.canonicalFile == it.absoluteFile && it.toPath().startsWith(root.toPath())) { "Invalid GitHub draft destination." }
            }
        }
        if (isPluginPath(path)) {
            val root = requireNotNull(pluginRoot) { "Plugin storage is unavailable." }.canonicalFile
            val suffix = relative.removePrefix("plugin-installations/")
            require(suffix == "native-marketplace-v1.json" || suffix.matches(Regex("optional_marketplace_v1/[a-z0-9-]{1,64}\\.zip"))) { "Invalid plugin backup file." }
            return File(root, suffix).also {
                require(it.canonicalFile == it.absoluteFile && it.toPath().startsWith(root.toPath())) { "Invalid plugin restore destination." }
            }
        }
        // Model paths are resolved by the app against its current preferred storage root.
        val root = roots.getValue(if (relative.startsWith("models/")) "external" else path.substringBefore('/'))
        return File(root, relative).also {
            require(it.canonicalFile == it.absoluteFile && it.canonicalFile.toPath().startsWith(root.toPath())) { "Invalid restore destination." }
        }
    }

    fun replacement(staging: File, paths: Set<String>, transactionId: String = UUID.randomUUID().toString()): Replacement = Replacement(staging, paths, transactionId)

    fun recoverInterruptedRestore(committedTransactionId: String?) {
        val file = transactionJournal ?: return
        if (!file.isFile) return
        val atomic = AtomicFile(file)
        val journal = atomic.openRead().bufferedReader().use { Json.decodeFromString<RestoreJournal>(it.readText()) }
        if (committedTransactionId != journal.id) {
            val markers = markerDirectory(file, journal.id)
            for (index in journal.entries.indices.reversed()) {
                val entry = journal.entries[index]
                // Older versions wrote started into the plan. New files use individual
                // intent markers. An existing file's preserved original is its own marker.
                if (!entry.existedBefore && !entry.started && !File(markers, index.toString()).isFile) continue
                val target = target(entry.path)
                val previous = previousFile(journal.id, entry.path)
                when {
                    previous.isFile || (entry.started && previous.isDirectory) -> {
                        check(!target.exists() || (target.isFile && target.delete())) { "Could not remove an interrupted restore file." }
                        check(target.parentFile!!.mkdirs() || target.parentFile!!.isDirectory)
                        check(previous.renameTo(target)) { "Could not recover a file interrupted during restore." }
                    }
                    !entry.existedBefore && target.isFile -> check(target.delete()) { "Could not remove an interrupted restore file." }
                }
            }
        }
        removeTransactionCopies(journal.id)
        atomic.delete()
    }

    inner class Replacement(private val staging: File, paths: Set<String>, private val id: String) {
        private val originals = mutableMapOf<File, File>()
        private val installed = mutableListOf<File>()
        private val createdDirectories = mutableListOf<File>()

        // Old archives can contain the recorder's live files. They belong to this
        // installation and must never race the logger's append/rotation writes.
        // Keep target() usable for recovering journals created by older versions.
        private val entries = paths.onEach(CompleteBackupArchive::validatePath)
            .filterNot(::isLocalDiagnosticPath).map { path -> RestoreJournalEntry(path, target(path).exists(), false) }

        fun apply() {
            require(entries.mapTo(hashSetOf()) { target(it.path) }.size == entries.size) { "Conflicting backup file locations." }
            // Publish the plan once. Rewriting and syncing all N entries for each
            // restored file made large archives quadratic inside the Room transaction.
            persistJournal()
            val markers = transactionJournal?.let { markerDirectory(it, id) }
            if (markers != null && entries.any { !it.existedBefore }) {
                check(markers.mkdir()) { "Could not create restore progress storage." }
            }

            entries.forEachIndexed { index, entry ->
                val path = entry.path
                val file = target(path)
                check(if (entry.existedBefore) file.isFile else !file.exists()) { "A restore destination changed or is a directory." }
                if (entry.existedBefore) {
                    val previous = previousFile(id, path)
                    check(previous.parentFile!!.mkdirs() || previous.parentFile!!.isDirectory)
                    check(file.renameTo(previous)) { "Could not preserve existing app files." }
                    originals[file] = previous
                }

                createParent(file.parentFile!!)
                File(staging, path).inputStream().use { input ->
                    val marker = if (!entry.existedBefore && markers != null) File(markers, index.toString()) else null
                    if (marker != null) check(marker.createNewFile()) { "Could not record restore progress." }
                    val output = try {
                        Files.newOutputStream(file.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
                    } catch (error: Exception) {
                        marker?.delete()
                        throw error
                    }
                    output.use {
                        installed += file
                        input.copyTo(it)
                    }
                }
            }
        }

        fun rollback() {
            installed.asReversed().forEach { check(!it.exists() || (it.isFile && it.delete())) }
            createdDirectories.asReversed().forEach { check(!it.exists() || it.delete()) }
            originals.forEach { (target, previous) ->
                check(target.parentFile!!.mkdirs() || target.parentFile!!.isDirectory)
                check(previous.renameTo(target)) { "Could not recover original app files." }
            }
            cleanup()
        }

        private fun createParent(directory: File) {
            if (directory.isDirectory) return
            createParent(requireNotNull(directory.parentFile))
            check(directory.mkdir()) { "Could not create restored file directory." }
            createdDirectories += directory
        }

        fun cleanup() {
            removeTransactionCopies(id)
            transactionJournal?.let { AtomicFile(it).delete() }
        }

        private fun persistJournal() {
            val file = transactionJournal ?: return
            val atomic = AtomicFile(file)
            val output = atomic.startWrite()
            try {
                output.write(Json.encodeToString(RestoreJournal(id, entries)).encodeToByteArray())
                atomic.finishWrite(output)
            } catch (error: Exception) {
                atomic.failWrite(output)
                throw error
            }
        }
    }

    private fun previousFile(id: String, path: String): File {
        val destination = target(path)
        val root = (roots.values + listOfNotNull(pluginRoot?.canonicalFile)).first { destination.toPath().startsWith(it.toPath()) }
        return File(root, ".full-restore-$id/${destination.relativeTo(root)}")
    }

    private fun markerDirectory(journal: File, id: String) = File(journal.parentFile, ".full-restore-started-$id")

    private fun removeTransactionCopies(id: String) {
        (roots.values + listOfNotNull(pluginRoot?.canonicalFile)).distinct().forEach { File(it, ".full-restore-$id").deleteRecursively() }
        transactionJournal?.let { markerDirectory(it, id).deleteRecursively() }
    }

    @Serializable
    private data class RestoreJournal(val id: String, val entries: List<RestoreJournalEntry>)

    @Serializable
    private data class RestoreJournalEntry(val path: String, val existedBefore: Boolean, val started: Boolean)

    companion object {
        fun isLocalDiagnosticPath(path: String): Boolean =
            path == "internal/diagnostics" ||
                path.startsWith("internal/diagnostics/") ||
                path == "external/diagnostics" ||
                path.startsWith("external/diagnostics/")

        fun isGitHubDraftPath(path: String): Boolean = path.startsWith("internal/github-workspace-drafts/")
        fun isPluginPath(path: String): Boolean = path.startsWith("internal/plugin-installations/")
    }
}
