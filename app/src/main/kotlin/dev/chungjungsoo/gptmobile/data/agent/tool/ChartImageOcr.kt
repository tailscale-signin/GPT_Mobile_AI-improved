package dev.chungjungsoo.gptmobile.data.agent.tool

import android.content.Context
import android.graphics.ImageDecoder
import dev.chungjungsoo.gptmobile.util.OfflinePhotoOcr
import java.nio.ByteBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** No file, external image upload, second HTTP request or remote fallback. */
internal object ChartImageOcr {
    suspend fun read(context: Context, bytes: ByteArray, format: String): String? {
        currentCoroutineContext().ensureActive()
        if (bytes.size !in 1..ChartImageReader.MAX_BYTES || format !in ChartImageReader.formats) return null
        return try {
            val scan = OfflinePhotoOcr.read(context.applicationContext, timeoutMillis = 10_000L, waitForSlot = false) {
                OfflinePhotoOcr.decode(ImageDecoder.createSource(ByteBuffer.wrap(bytes)), chartFormat = format)
            } ?: return null
            // Missing labels or scores can associate a number with the wrong row.
            if (scan.incomplete) return null
            ChartImageReader.transcript(
                scan.lines.map { line ->
                    ChartImageReader.Span(line.left, (line.top + line.bottom) / 2, line.bottom - line.top, line.text)
                }
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            null
        }
    }
}
