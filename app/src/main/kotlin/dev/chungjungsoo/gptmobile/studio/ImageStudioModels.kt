package dev.chungjungsoo.gptmobile.studio

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder

/** Owns only imported copies. Original documents and other model stores are never deleted. */
internal object ImageStudioModels {
    private const val MAX_BYTES = 16L * 1024 * 1024 * 1024

    private fun root(context: Context): File = File(context.noBackupFilesDir, "image-studio/models").apply { mkdirs() }

    fun model(context: Context): File? = listOf("model.safetensors", "model.gguf")
        .map { File(root(context), it) }.firstOrNull { it.isFile }

    @Synchronized
    fun importModel(context: Context, uri: Uri) {
        val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: error("Model name unavailable")
        val extension = name.substringAfterLast('.', "").lowercase()
        require(extension in setOf("safetensors", "gguf")) { "Choose an SD model in safetensors or GGUF format" }
        val directory = root(context)
        val temporary = File(directory, "import.part")
        try {
            checkNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                temporary.outputStream().use { output ->
                    val buffer = ByteArray(1024 * 1024)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= MAX_BYTES && directory.usableSpace > count) { "Insufficient storage or model too large" }
                        output.write(buffer, 0, count)
                    }
                }
            }
            RandomAccessFile(temporary, "r").use { file ->
                require(file.length() > 16)
                val header = ByteArray(8)
                file.readFully(header)
                if (extension == "gguf") {
                    require(String(header, 0, 4, Charsets.US_ASCII) == "GGUF")
                } else {
                    val length = java.nio.ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).long
                    require(length in 2..16_777_216 && length + 8 < file.length())
                    require(file.read() == '{'.code)
                }
            }
            val destination = File(directory, "model.$extension")
            check(temporary.renameTo(destination)) { "Unable to save model" }
            listOf("safetensors", "gguf").filter { it != extension }.forEach { File(directory, "model.$it").delete() }
        } finally {
            temporary.delete()
        }
    }

    @Synchronized
    fun remove(context: Context) {
        model(context)?.let { check(it.delete()) }
    }
}
