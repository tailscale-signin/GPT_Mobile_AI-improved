package dev.chungjungsoo.gptmobile.data.agent.tool

import android.graphics.ImageDecoder
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.nio.ByteBuffer
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/** No file, external image upload, second HTTP request or remote fallback. */
internal object ChartImageOcr {
    private val slot = Semaphore(1)

    suspend fun read(bytes: ByteArray, format: String): String? = withContext(Dispatchers.IO) {
        if (bytes.size !in 1..ChartImageReader.MAX_BYTES || format !in ChartImageReader.formats || !slot.tryAcquire()) return@withContext null
        var pending = false
        try {
            ensureActive()
            val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                val w = info.size.width
                val h = info.size.height
                require(info.mimeType == format && !info.isAnimated && w in 80..8192 && h in 80..8192 && w.toLong() * h <= 16_000_000L)
                val scale = maxOf(1.0, maxOf(w, h) / 1600.0)
                decoder.setTargetSize((w / scale).toInt(), (h / scale).toInt())
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            try {
                ensureActive()
                val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                try {
                    val task = recognizer.process(InputImage.fromBitmap(bitmap, 0))
                    // An interrupted waiter does not cancel ML Kit. Hold the bitmap and slot until it finishes.
                    task.addOnCompleteListener(Dispatchers.IO.asExecutor()) {
                        try {
                            recognizer.close()
                        } finally {
                            bitmap.recycle()
                            slot.release()
                        }
                    }
                    pending = true
                    val text = runInterruptible { com.google.android.gms.tasks.Tasks.await(task, 10, TimeUnit.SECONDS) }
                    ensureActive()
                    val spans = text.textBlocks.asSequence().flatMap { it.lines.asSequence() }.take(513).map { line ->
                        val box = requireNotNull(line.boundingBox)
                        ChartImageReader.Span(box.left, box.centerY(), box.height(), line.text)
                    }.toList()
                    ChartImageReader.transcript(spans)
                } finally {
                    if (!pending) recognizer.close()
                }
            } finally {
                if (!pending) bitmap.recycle()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            ensureActive()
            null
        } finally {
            if (!pending) slot.release()
        }
    }
}
