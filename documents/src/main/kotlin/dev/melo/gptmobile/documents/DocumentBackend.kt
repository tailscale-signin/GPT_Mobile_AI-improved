package dev.melo.gptmobile.documents

import android.content.Context
import dev.chungjungsoo.gptmobile.documents.engine.DocumentTextEngine
import dev.chungjungsoo.gptmobile.util.DocumentTextExtractor
import dev.chungjungsoo.gptmobile.util.PlayDocumentBackend
import java.io.File

class DocumentBackend : PlayDocumentBackend {
    override fun extract(context: Context?, file: File, mimeType: String, pageStart: Int, pageLimit: Int): DocumentTextExtractor.Result {
        val result = try {
            DocumentTextEngine.extract(context, file, mimeType, pageStart, pageLimit)
        } catch (_: DocumentTextEngine.PdfWithoutText) {
            throw DocumentTextExtractor.PdfWithoutText()
        }
        return DocumentTextExtractor.Result(result.text, result.note, result.firstPage, result.lastPage, result.totalPages, result.nextPage, result.warnings, result.pageEnds)
    }

    override fun requirePdfPermission(file: File) = DocumentTextEngine.requirePdfExtractionPermission(file)
}
