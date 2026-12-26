package dev.melo.gptmobile.documentplugin

import dev.chungjungsoo.gptmobile.util.DocumentTextExtractor
import dev.chungjungsoo.gptmobile.util.PdfPageTextWriter
import java.io.File
import java.io.RandomAccessFile
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentEngineTest {
    @Test fun officeExtractionReadsTheSelectedWorkbookWithoutChangingIt() {
        val input = File.createTempFile("selected", ".xls")
        try {
            HSSFWorkbook().use { workbook ->
                workbook.createSheet("Test").createRow(0).createCell(0).setCellValue("Toronto 2026")
                input.outputStream().use { workbook.write(it) }
            }
            val before = input.readBytes()
            val result = DocumentTextExtractor.extract(null, input, "application/vnd.ms-excel")
            assertTrue("Toronto 2026" in result.text)
            assertTrue(before.contentEquals(input.readBytes()))
        } finally {
            input.delete()
        }
    }

    @Test fun oversizedInputIsRejectedBeforeParsing() {
        val input = File.createTempFile("oversize", ".doc")
        try {
            RandomAccessFile(input, "rw").use { it.setLength(DocumentTextExtractor.MAX_DOCUMENT_BYTES + 1) }
            assertThrows(IllegalArgumentException::class.java) { DocumentTextExtractor.extract(null, input, "application/msword") }
        } finally {
            input.delete()
        }
    }

    @Test fun partialPdfPageIsRetriedWithoutDuplicatingText() {
        val writer = PdfPageTextWriter(1, 2, 8)
        writer.beginPage(1)
        writer.write("First")
        writer.endPage(1)
        writer.beginPage(2)
        assertThrows(PdfPageTextWriter.LimitReached::class.java) { writer.write("Second") }
        assertEquals("First", writer.toString())
        assertEquals(2, writer.nextPage)
    }
}
