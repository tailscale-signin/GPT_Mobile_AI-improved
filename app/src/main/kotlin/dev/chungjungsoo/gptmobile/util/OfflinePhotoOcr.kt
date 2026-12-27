package dev.chungjungsoo.gptmobile.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import java.io.DataInputStream
import java.io.InputStream
import java.security.MessageDigest
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeoutOrNull

/** Native inference cannot be interrupted. Cancellation stops waiting immediately, but only the
 * worker that owns the image releases its permit, after native code and cleanup have finished. */
internal class OfflineOcrWorker {
    private val slot = Semaphore(1)
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    suspend fun <T : Any> run(timeoutMillis: Long, waitForSlot: Boolean, action: CoroutineScope.() -> T): T? =
        withTimeoutOrNull(timeoutMillis) {
            if (waitForSlot) {
                slot.acquire()
            } else if (!slot.tryAcquire()) {
                return@withTimeoutOrNull null
            }
            val task = worker.async { action() }
            task.invokeOnCompletion { slot.release() }
            try {
                task.await()
            } finally {
                task.cancel()
            }
        }
}

/** Bundled models and pixels only. No network, external storage, analytics or recognized-text cache. */
internal object OfflinePhotoOcr {
    private const val MAX_EDGE = 1600
    private val worker = OfflineOcrWorker()
    private val library by lazy { System.loadLibrary("nexus_photo_ocr") }

    @JvmStatic
    private external fun recognize(argb: IntArray, width: Int, height: Int, detector: ByteArray, recognizer: ByteArray): Array<String>

    data class Line(val left: Int, val top: Int, val right: Int, val bottom: Int, val text: String)

    internal fun targetSize(width: Int, height: Int): Pair<Int, Int> {
        require(width > 0 && height > 0)
        val scale = minOf(1.0, MAX_EDGE.toDouble() / maxOf(width, height))
        return maxOf(1, (width * scale).roundToInt()) to maxOf(1, (height * scale).roundToInt())
    }

    fun decode(source: ImageDecoder.Source, chartFormat: String? = null): Bitmap =
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val width = info.size.width
            val height = info.size.height
            require(!info.isAnimated)
            if (chartFormat != null) {
                require(info.mimeType == chartFormat && width in 80..8192 && height in 80..8192 && width.toLong() * height <= 16_000_000L)
            } else {
                // ChatPhotoFiles already produced and verified this still image.
                require(width in 1..2048 && height in 1..2048)
            }
            val (w, h) = targetSize(width, height)
            decoder.setTargetSize(w, h)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        }

    internal fun verifiedBytes(source: InputStream, size: Int, sha256: String): ByteArray = DataInputStream(source).use { input ->
        val bytes = ByteArray(size)
        input.readFully(bytes)
        check(input.read() == -1)
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        check(digest.joinToString("") { "%02x".format(it) } == sha256)
        bytes
    }

    internal fun lines(rows: Array<String>, width: Int, height: Int): List<Line> {
        require(rows.size <= 512)
        var remaining = 64 * 1024
        return rows.mapNotNull { row ->
            require(row.length <= 2048)
            val parts = row.split('\t', limit = 5)
            require(parts.size == 5)
            val left = parts[0].toInt()
            val top = parts[1].toInt()
            val right = parts[2].toInt()
            val bottom = parts[3].toInt()
            require(left in 0 until width && top in 0 until height && right in (left + 1)..width && bottom in (top + 1)..height)
            val text = parts[4].filterNot { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }.trim()
            remaining -= text.length
            require(remaining >= 0)
            if (text.isEmpty()) null else Line(left, top, right, bottom, text)
        }
    }

    class Scan(val lines: List<Line>, val incomplete: Boolean)

    internal fun transcript(rows: Array<String>, width: Int, height: Int): Scan {
        val incomplete = rows.firstOrNull() == "!partial"
        require(rows.size <= if (incomplete) 513 else 512)
        val parsed = lines(if (incomplete) rows.copyOfRange(1, rows.size) else rows, width, height)
        require(!incomplete || parsed.isNotEmpty())
        return Scan(parsed, incomplete)
    }

    // Only immutable, digest-checked application assets are cached. The worker serializes access.
    private var models: Pair<ByteArray, ByteArray>? = null

    private fun verifiedModels(context: Context) = models ?: (
        verifiedBytes(
            context.assets.open("ocr/PP-OCRv6_det_tiny.onnx"),
            1_829_618,
            "f42c0fbd294d95eac1a550e131b277dac97462c8025fa4b6c3cec1b7894bd3d5"
        ) to verifiedBytes(
            context.assets.open("ocr/PP-OCRv6_rec_tiny.onnx"),
            1_269_595,
            "38cd559cb4b24c5056592d981b13e086f9472db9b3c8968296f0d0c2b4a65531"
        )
        ).also { models = it }

    suspend fun read(context: Context, timeoutMillis: Long, waitForSlot: Boolean, decodeImage: () -> Bitmap): Scan? =
        worker.run(timeoutMillis, waitForSlot) {
            ensureActive()
            val bitmap = decodeImage()
            val width = bitmap.width
            val height = bitmap.height
            val pixels = try {
                ensureActive()
                require(width in 1..MAX_EDGE && height in 1..MAX_EDGE)
                IntArray(width * height).also { bitmap.getPixels(it, 0, width, 0, 0, width, height) }
            } finally {
                bitmap.recycle()
            }
            try {
                ensureActive()
                library
                val (detector, recognizer) = verifiedModels(context)
                ensureActive()
                val rows = recognize(pixels, width, height, detector, recognizer)
                ensureActive()
                transcript(rows, width, height)
            } catch (failure: LinkageError) {
                throw IllegalStateException("Offline text recognition unavailable.", failure)
            } finally {
                pixels.fill(0)
            }
        }
}
