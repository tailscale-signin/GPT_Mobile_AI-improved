package dev.chungjungsoo.gptmobile.util

import android.content.Context
import java.io.File

/** Stable host contract. The parser implementation is loaded only after Play installs it. */
object DocumentTextExtractor {
    const val MAX_TEXT_CHARS = 80_000
    const val MAX_DOCUMENT_BYTES = 50L * 1024 * 1024

    data class Result(
        val text: String,
        val note: String? = null,
        val firstPage: Int? = null,
        val lastPage: Int? = null,
        val totalPages: Int? = null,
        val nextPage: Int? = null,
        val warnings: List<String> = emptyList(),
        val pageEnds: List<Int> = emptyList()
    )

    class PdfWithoutText : IllegalArgumentException("This PDF has no readable text layer. Use a PDF-capable profile or attach a scanned page to a vision model.")

    private fun backend(): PlayDocumentBackend {
        dev.chungjungsoo.gptmobile.RuntimePlugin.DOCUMENTS.requireInstalled()
        return Class.forName("dev.melo.gptmobile.documents.DocumentBackend")
            .getDeclaredConstructor().newInstance() as PlayDocumentBackend
    }

    fun extract(context: Context?, file: File, mimeType: String, pageStart: Int = 1, pageLimit: Int = 100): Result =
        backend().extract(context, file, mimeType, pageStart, pageLimit)

    internal fun requirePdfExtractionPermission(file: File) = backend().requirePdfPermission(file)

    internal fun forChatAttachment(context: Context, file: File, mimeType: String, acceptsOriginalPdf: Boolean): Result? =
        try {
            extract(context, file, mimeType)
        } catch (missing: PdfWithoutText) {
            if (!acceptsOriginalPdf || mimeType != "application/pdf") throw missing
            null
        }
}

interface PlayDocumentBackend {
    fun extract(context: Context?, file: File, mimeType: String, pageStart: Int, pageLimit: Int): DocumentTextExtractor.Result
    fun requirePdfPermission(file: File)
}
