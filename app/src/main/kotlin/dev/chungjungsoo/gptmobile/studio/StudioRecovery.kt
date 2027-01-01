package dev.chungjungsoo.gptmobile.studio

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal const val STUDIO_MIB = 1_048_576L
internal const val STUDIO_PAID_TIMEOUT_MS = 480_000L

internal val StudioRoute.paidRender get() = this == StudioRoute.OPENROUTER || this == StudioRoute.GEMINI || this == StudioRoute.FREE

/** Never repeat a POST that may have reached a paid provider. Only unsent requests or status reads retry. */
internal fun StudioJob.waitForNetwork(error: Exception, attempt: Int): Boolean {
    if (!active || request.model.route == StudioRoute.DEVICE) return false
    val transient = error is IOException || error is StudioHttpFailure && error.code in setOf(408, 429, 502, 503, 504)
    return transient && (stage == StudioStage.QUEUED || remoteId != null) && attempt < 12
}

/** Keep some headroom for journal updates, thumbnails and other apps after a successful write. */
internal class StudioSpaceUnavailable(message: String) : IllegalStateException(message)

internal fun requireStudioSpace(directory: File, bytes: Long, mesh: Boolean = false) {
    val free = generateSequence(directory) { it.parentFile }.firstOrNull { it.isDirectory }?.usableSpace ?: 0L
    if (bytes < 0 || free - 32 * STUDIO_MIB < bytes) {
        val required = bytes / STUDIO_MIB + 32 + if (bytes % STUDIO_MIB == 0L) 0 else 1
        throw StudioSpaceUnavailable((if (mesh) "3D · " else "") + "This device needs at least $required MiB free to continue.")
    }
}

internal fun StudioRequest.checkStorage(directory: File) {
    val limit = when {
        model.route == StudioRoute.DEVICE && model.id == "device-tools" -> 72 * STUDIO_MIB
        model.route == StudioRoute.DEVICE || mask != null -> 48 * STUDIO_MIB
        else -> STUDIO_OUTPUT_LIMIT.toLong()
    }
    requireStudioSpace(directory, limit * count.coerceIn(1, 4))
}

/** The first startup or session, whichever runs first, clears the previous process's private files. */
internal class PrivateStudioCleanup {
    private val cleaned = mutableSetOf<File>()

    @Synchronized
    fun run(cache: File) {
        for (name in listOf("studio-private", "mesh-private", "studio-masks")) {
            val root = File(cache, name)
            if (root in cleaned) continue
            if (!root.exists() || root.deleteRecursively()) cleaned.add(root)
        }
    }
}

internal val privateStudioCleanup = PrivateStudioCleanup()

/** A stale journal must never turn an in-flight submission back into a queued request. */
internal fun File.invalidateStudioMirror() {
    val mirror = File(parentFile, "$name.safe")
    check(!mirror.exists() || mirror.delete()) { "Could not update the media library safely." }
}

/** Best-effort second copy of the *committed* state only. Uncommitted copies are never read. */
internal fun File.mirrorStudioRecord(bytes: ByteArray) {
    val temp = File(parentFile, "$name.mirror-part")
    try {
        temp.outputStream().use {
            it.write(bytes)
            it.fd.sync()
        }
        temp.renameTo(File(parentFile, "$name.safe"))
    } catch (_: IOException) {
        // The primary was already committed, so a mirror failure cannot fail or retry the job.
    } finally {
        temp.delete()
    }
}

internal fun <T : Any> File.readStudioRecord(decode: (String) -> T): T? {
    for (candidate in listOf(this, File(parentFile, "$name.safe"))) {
        val result = runCatching {
            require(candidate.isFile && candidate.length() in 1..1_048_576)
            require(candidate.canonicalFile.parentFile == parentFile?.canonicalFile)
            val text = candidate.readText()
            decode(text).also {
                if (candidate != this) {
                    // Repair the primary for backups. Never require free space to read a valid copy.
                    val temp = File(parentFile, "$name.repair")
                    try {
                        temp.outputStream().use { stream ->
                            stream.write(text.encodeToByteArray())
                            stream.fd.sync()
                        }
                        temp.renameTo(this)
                    } catch (_: IOException) {
                        // Leave the valid mirror in place for the next startup.
                    } finally {
                        temp.delete()
                    }
                }
            }
        }.getOrNull()
        if (result != null) return result
    }
    return null
}

private val recoveredImage = Regex("[a-f0-9-]{36}[.](png|jpg|webp)")
private val recoveredMesh = Regex("model[.](glb|png|blend|stl|fbx|zip|3mf|usdz)")

/** Never export prompts, upload inputs, journal data, previews, arbitrary paths or unfinished downloads. */
internal fun File.recoverableMedia(mesh: Boolean): List<File> {
    val pattern = if (mesh) recoveredMesh else recoveredImage
    return listFiles().orEmpty().filter {
        pattern.matches(it.name) &&
            it.isFile &&
            it.length() in 1..96 * STUDIO_MIB &&
            it.canonicalFile == File(canonicalFile, it.name)
    }.sortedBy { it.name }
}

internal suspend fun File.exportDamagedMedia(mesh: Boolean, output: OutputStream) {
    val files = recoverableMedia(mesh)
    check(files.isNotEmpty()) { "No finished files to recover." }
    ZipOutputStream(output.buffered()).use { archive ->
        val buffer = ByteArray(65536)
        for (file in files) {
            archive.putNextEntry(ZipEntry(file.name))
            file.inputStream().use { input ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count <= 0) break
                    archive.write(buffer, 0, count)
                }
            }
            archive.closeEntry()
        }
    }
}

/** Gateway messages appear in history. Keep short diagnostics, never tokens, URLs or paths. */
internal fun gatewayImageMessage(raw: String?): String? {
    val text = raw?.trim()?.takeIf { it.length in 1..180 } ?: return null
    if (!text.matches(Regex("[A-Za-z0-9 .,!'()%-]+"))) return null
    if (Regex("(?i)\\b(?:bearer|authorization|cookie|password|secret|api[ -]?key|token|https?)\\b|[A-Za-z0-9-]{32,}").containsMatchIn(text)) return null
    if (text == "GPU memory is low. Unload an idle model before rendering.") {
        return "Update Gateway on your PC for automatic model switching, then retry this image."
    }
    return text
}
