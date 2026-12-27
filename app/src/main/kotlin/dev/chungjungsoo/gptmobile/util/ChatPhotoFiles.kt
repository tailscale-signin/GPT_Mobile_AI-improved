package dev.chungjungsoo.gptmobile.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import java.io.File
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.Semaphore
import kotlin.math.roundToInt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Bounded CPU/RAM even when a picker or a queued multi-profile run prepares many photos. */
internal object ChatPhotoFiles {
    private val slots = Semaphore(2, true)
    private const val MAX_EDGE = 2048
    private const val UNAVAILABLE = "Could not open this photo. Choose it again before sending."

    fun isPrepared(context: Context, file: File): Boolean =
        file.name.startsWith("chat-upload-") && file.canonicalFile.parentFile == context.cacheDir.canonicalFile

    private fun digest(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val chunk = ByteArray(32 * 1024)
            while (true) {
                val n = input.read(chunk)
                if (n <= 0) break
                md.update(chunk, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun source(context: Context, path: String): ImageDecoder.Source {
        if (path.startsWith("content://")) return ImageDecoder.createSource(context.contentResolver, Uri.parse(path))
        val file = File(path.removePrefix("file://")).canonicalFile
        require(
            listOf(context.filesDir, context.cacheDir, context.noBackupFilesDir).any {
                file.path.startsWith(it.canonicalPath + File.separator)
            }
        ) { UNAVAILABLE }
        return ImageDecoder.createSource(file)
    }

    // ImageDecoder applies the EXIF transform. A fresh encoding drops GPS and camera metadata.
    fun prepare(context: Context, path: String): FileUtils.AttachmentPreparationResult? {
        slots.acquire()
        try {
            var resized = false
            var opaquePhoto = false
            val bitmap = ImageDecoder.decodeBitmap(source(context, path)) { decoder, info, _ ->
                require(!info.isAnimated) { "Choose a still image or a still frame of this animation." }
                val width = info.size.width
                val height = info.size.height
                require(width > 0 && height > 0 && width.toLong() * height <= 250_000_000L) { UNAVAILABLE }
                opaquePhoto = info.mimeType in setOf("image/jpeg", "image/heic", "image/heif", "image/avif")
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                val scale = minOf(1.0, MAX_EDGE.toDouble() / maxOf(width, height))
                resized = scale < 1.0
                decoder.setTargetSize(maxOf(1, (width * scale).roundToInt()), maxOf(1, (height * scale).roundToInt()))
            }
            try {
                val jpeg = opaquePhoto && !bitmap.hasAlpha()
                val type = if (jpeg) "image/jpeg" else "image/png"
                val file = FileUtils.newImageUploadFile(context.cacheDir, type)
                var keep = false
                try {
                    val ok = file.outputStream().buffered().use {
                        bitmap.compress(if (jpeg) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG, 94, it)
                    }
                    if (!ok || file.length() !in 1..FileUtils.MAX_UPLOAD_SIZE_BYTES) return null
                    val result = FileUtils.AttachmentPreparationResult(file.absolutePath, type, resized, digest(file))
                    keep = true
                    return result
                } finally {
                    if (!keep) file.delete()
                }
            } finally {
                bitmap.recycle()
            }
        } catch (_: java.io.IOException) {
            return null
        } finally {
            slots.release()
        }
    }

    // Only the verified local derivative is read. Never change the stored attachment,
    // its digest or another provider's copy while preparing a Gateway-only payload.
    suspend fun encodeGateway(context: Context, file: File, limit: Int): FileUtils.EncodedImage? {
        require(isPrepared(context, file) && limit in 1..GatewayPhotoBudget.MAX_BYTES)
        slots.acquire()
        try {
            currentCoroutineContext().ensureActive()
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            require(bounds.outWidth in 1..MAX_EDGE && bounds.outHeight in 1..MAX_EDGE)
            val original = BitmapFactory.decodeFile(file.path) ?: return null
            try {
                val jpeg = !original.hasAlpha()
                val format = if (jpeg) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG
                val output = LimitedImage(limit)
                val max = maxOf(original.width, original.height)
                for (edge in listOf(max, 1600, 1280, 1024, 800, 640, 512, 384).filter { it <= max }.distinct()) {
                    currentCoroutineContext().ensureActive()
                    val scale = edge.toDouble() / max
                    val frame = if (edge == max) {
                        original
                    } else {
                        Bitmap.createScaledBitmap(original, maxOf(1, (original.width * scale).roundToInt()), maxOf(1, (original.height * scale).roundToInt()), true)
                    }
                    try {
                        val qualities = if (jpeg && edge == max) listOf(87, 76) else listOf(82)
                        for (quality in qualities) {
                            currentCoroutineContext().ensureActive()
                            output.size = 0
                            if (frame.compress(format, quality, output) && output.size in 1..limit) {
                                val bytes = output.buffer.copyOf(output.size)
                                return try {
                                    FileUtils.EncodedImage(if (jpeg) "image/jpeg" else "image/png", Base64.getEncoder().encodeToString(bytes))
                                } finally {
                                    bytes.fill(0)
                                }
                            }
                        }
                    } finally {
                        if (frame !== original) frame.recycle()
                    }
                }
                return null
            } finally {
                original.recycle()
            }
        } finally {
            slots.release()
        }
    }

    // Android encoders can continue writing after the limit. Count those bytes without retaining them.
    private class LimitedImage(limit: Int) : OutputStream() {
        val buffer = ByteArray(limit)
        var size = 0
        override fun write(b: Int) {
            if (size < buffer.size) buffer[size] = b.toByte()
            size++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len <= buffer.size - size) b.copyInto(buffer, size, off, off + len)
            size += len
        }
    }

    fun resolve(context: Context, attachment: ChatAttachment): ChatAttachment {
        val cached = File(attachment.preparedFilePath)
        val expected = attachment.preparedImageDigest
        if (expected != null &&
            isPrepared(context, cached) &&
            cached.isFile &&
            cached.length() in 1..FileUtils.MAX_UPLOAD_SIZE_BYTES &&
            runCatching { digest(cached) }.getOrNull() == expected
        ) {
            return attachment.copy(sizeBytes = cached.length())
        }
        val path = attachment.localFilePath.takeIf { FileUtils.validateFileSize(context, it) }
            ?: attachment.preparedFilePath.takeIf { expected == null && FileUtils.validateFileSize(context, it) }
            ?: error(UNAVAILABLE)
        val copy = prepare(context, path) ?: error(UNAVAILABLE)
        val file = File(copy.preparedFilePath)
        val size = FileUtils.getImageDimensionsForDisplay(context, file.path)
        if (size == null || (expected != null && copy.imageDigest != expected)) {
            file.delete()
            error("This photo has changed. Choose it again before sending.")
        }
        return attachment.copy(
            preparedFilePath = file.path,
            preparedImageDigest = copy.imageDigest,
            width = size.first,
            height = size.second,
            sizeBytes = file.length(),
            mimeType = copy.mimeType,
            wasResized = copy.wasResized,
            providerRefs = if (expected == null) emptyList() else attachment.providerRefs
        )
    }
}
