package dev.melo.gptmobile.imageplugin

import java.io.File
import java.io.InputStream

/** The host sends a read-only descriptor and replaces imported weights by atomic rename. */
internal object ImageModelSource {
    private const val MAX_BYTES = 16L * 1024 * 1024 * 1024
    private const val HEADROOM = 768L * 1024 * 1024

    fun admitted(size: Long, available: Long, lowMemory: Boolean): Boolean =
        !lowMemory && size in 17..MAX_BYTES && available >= size * 2 + HEADROOM

    fun prepare(directory: File, extension: String, fd: Int, size: Long, fallback: () -> InputStream): File {
        require(extension == "gguf" || extension == "safetensors")
        require(size in 17..MAX_BYTES && fd >= 0)
        // The pinned native loader identifies GGUF and safetensors by header, not filename.
        // Keep the original descriptor open through the native call. Some Android policies
        // prohibit re-opening an inherited descriptor, so probe it before choosing this path.
        val descriptor = File("/proc/self/fd/$fd")
        val accessible = try {
            descriptor.isFile && descriptor.inputStream().use { it.channel.size() == size && it.read() >= 0 }
        } catch (_: java.io.IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
        if (accessible) return descriptor
        val target = File(directory, "model.$extension")
        require(directory.usableSpace > size && target.createNewFile())
        try {
            fallback().use { source ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(1024 * 1024)
                    var copied = 0L
                    while (copied < size) {
                        val count = source.read(buffer, 0, minOf(buffer.size.toLong(), size - copied).toInt())
                        check(count > 0 && directory.usableSpace > count)
                        output.write(buffer, 0, count)
                        copied += count
                    }
                    check(source.read() == -1)
                }
            }
            return target
        } catch (error: Exception) {
            target.delete()
            throw error
        }
    }
}
