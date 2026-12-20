package dev.chungjungsoo.gptmobile.data.privacy

import java.io.File
import java.nio.file.Files

/** The source and resized copies may have independent owners. Never delete a shared path or follow a link. */
internal class ConversationAttachmentFiles(roots: List<File>, private val referenced: (String) -> Boolean) {
    private val ownedRoots = roots.map { it.canonicalFile.toPath() }

    enum class Removal { REMOVED, ABSENT, SHARED, EXTERNAL, FAILED }

    fun remove(path: String): Removal {
        if (path.isBlank()) return Removal.ABSENT
        if ('\u0000' in path) return Removal.FAILED
        val source = File(path)
        if (!source.isAbsolute || Files.isSymbolicLink(source.toPath())) return Removal.EXTERNAL
        val file = runCatching { source.canonicalFile }.getOrNull() ?: return Removal.FAILED
        val location = file.toPath()
        val root = ownedRoots.firstOrNull { location.startsWith(it) && location != it } ?: return Removal.EXTERNAL
        // Legacy uploads and resized images are direct children. Never traverse into unrelated app stores.
        if (location.parent != root && root.relativize(location).getName(0).toString() !in setOf("attachments", "share-inbox")) return Removal.EXTERNAL
        if (!file.exists()) return Removal.ABSENT
        if (!file.isFile) return Removal.EXTERNAL
        if (referenced(path) || (file.path != path && referenced(file.path))) return Removal.SHARED
        return if (file.delete()) Removal.REMOVED else Removal.FAILED
    }
}
