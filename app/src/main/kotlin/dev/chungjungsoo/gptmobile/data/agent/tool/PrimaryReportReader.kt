package dev.chungjungsoo.gptmobile.data.agent.tool

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import dev.chungjungsoo.gptmobile.util.DocumentExtraction
import dev.chungjungsoo.gptmobile.util.DocumentTextExtractor
import dev.chungjungsoo.gptmobile.util.OfflinePhotoOcr
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible

/** Only runs inside read_url on the authorized, complete, bounded temporary download. */
internal object PrimaryReportReader {
    suspend fun read(context: Context, file: File, task: String, ultra: Boolean, direct: Boolean, aliases: Set<String>): DocumentTextExtractor.Result {
        runInterruptible { DocumentExtraction.requirePdfExtractionPermission(context, file) }
        val total = runInterruptible {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                PdfRenderer(fd).use { it.pageCount }
            }
        }
        if (total < 1) throw DocumentReadException(DocumentReadProblem.INVALID_FILE)
        if (total > 10000) throw DocumentReadException(DocumentReadProblem.PAGE_LIMIT)
        val deadline = currentCoroutineContext()[ReadUrlDeadline]
        val end = minOf(total, 1200)
        val pages = mutableMapOf<Int, PrimaryReport.Page>()
        var next = 1
        var batches = 0
        var batchSize = 100
        while (next <= end && batches++ < 12 && (deadline?.remainingMillis() ?: Long.MAX_VALUE) > 1500L) {
            currentCoroutineContext().ensureActive()
            val result = try {
                runInterruptible { DocumentExtraction.extract(context, file, "application/pdf", next, minOf(batchSize, end - next + 1)) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                break
            }
            val last = requireNotNull(result.lastPage)
            require(result.firstPage == next && result.totalPages == total && last in next..minOf(end, next + batchSize - 1))
            // A legacy companion may return valid text but no offsets. Ask for
            // one page at a time from the same file under the original limits.
            if (result.pageEnds.isEmpty() && last > next) {
                if (batchSize == 1) break
                batchSize = 1
                continue
            }
            for ((number, text) in PrimaryReport.split(result.text, next, last, result.pageEnds)) {
                val partial = number == last && result.warnings.any { "partial" in it || "text limit" in it }
                pages[number] = PrimaryReport.Page(number, text, incomplete = partial)
            }
            next = last + 1
        }
        val exhaustive = ultra || PrimaryReport.wantsAll(task)
        val targets = if (exhaustive) {
            (1..end).toList()
        } else {
            runInterruptible { PrimaryReport.sample(task, total, pages.values) }
        }
        val unread = targets.filterTo(linkedSetOf()) {
            it in 1..end && (pages[it]?.text.isNullOrBlank() || pages[it]?.text?.contains('\uFFFD') == true)
        }
        // A text-rich PRO selection should not wait for unrelated image attachments.
        val priority = (listOf(1, end, end - 1, end - 2, 2) + unread).distinct().filter { it in unread }
        for (number in priority) {
            currentCoroutineContext().ensureActive()
            if ((deadline?.remainingMillis() ?: Long.MAX_VALUE) < 3500L) break
            val scan = try {
                OfflinePhotoOcr.read(context.applicationContext, timeoutMillis = 2500, waitForSlot = false) {
                    render(file, number)
                } ?: break
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                break
            } catch (_: UnsatisfiedLinkError) {
                break
            }
            val text = scan.lines.joinToString("\n") { it.text }
            if (text.isNotBlank()) pages[number] = PrimaryReport.Page(number, text.take(6000), ocr = true, incomplete = scan.incomplete || text.length > 6000)
        }
        if (pages.values.none { it.text.isNotBlank() }) {
            val exhausted = (deadline?.remainingMillis() ?: Long.MAX_VALUE) < 3500L
            throw DocumentReadException(if (exhausted) DocumentReadProblem.PAGE_BUDGET else DocumentReadProblem.NO_TEXT)
        }
        val review = runInterruptible { PrimaryReport.review(task, total, pages.values, ultra, direct, aliases) }
            ?: throw DocumentReadException(DocumentReadProblem.UNRELATED)
        val text = review.render(32_000)
        if (text.isBlank()) throw DocumentReadException(DocumentReadProblem.NO_TEXT)
        return DocumentTextExtractor.Result(text = text, note = review.scope, totalPages = total, warnings = listOf(review.scope))
    }

    private fun render(file: File, number: Int): Bitmap =
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { renderer ->
                renderer.openPage(number - 1).use { page ->
                    val (width, height) = OfflinePhotoOcr.targetSize(page.width * 2, page.height * 2)
                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    try {
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bitmap
                    } catch (failure: Throwable) {
                        bitmap.recycle()
                        throw failure
                    }
                }
            }
        }
}
