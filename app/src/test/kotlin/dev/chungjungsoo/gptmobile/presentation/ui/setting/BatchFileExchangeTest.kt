package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterBatchClient
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 36], application = android.app.Application::class)
class BatchFileExchangeTest {
    private val fixture = """
        {"id":"batch-1","status":"completed","results":[
          {"custom_id":"row-10","error":{"message":"No capacity"}},
          {"custom_id":"row-3","response":{"body":{"choices":[{"message":{"content":[{"text":"R&D <test>"}]}}]}}},
          {"custom_id":"row-1","response":{"choices":[{"message":{"content":"123"}}]}},
          {"custom_id":"row-5","error":"Timeout"}
        ]}
    """.trimIndent()

    @Test
    fun preserveSourceNumbersAndOnlyRecoverKnownFailures() {
        val rows = batchOutputs(fixture)
        assertEquals(listOf("row-1", "row-3", "row-5", "row-10"), rows.map { it.id })
        assertEquals(listOf("123", "R&D <test>", "Timeout", "No capacity"), rows.map { it.text })
        val originals = mapOf("row-1" to "Keep", "row-5" to "Draft 5", "row-10" to "Draft 10")
        assertEquals("Draft 5\nDraft 10", failedBatchDraft(rows, originals))
        assertNull(failedBatchDraft(rows, originals - "row-10"))
        assertNull(failedBatchDraft(rows, originals + ("row-10" to "a\nb")))
        assertNull(failedBatchDraft(rows.filterNot { it.failed }, originals))
        assertTrue(runCatching { batchOutputs(fixture.replace("row-10", "row-1")) }.isFailure)
    }

    @Test
    fun uncertainChargesStayVisibleButOnlySafeFailuresEnterTheBulkDraft() {
        val output = batchOutputs(
            """{"results":[
                {"custom_id":"row-1","response":{"output_text":"Complete"}},
                {"custom_id":"row-2","error":"Interrupted","check_usage":true},
                {"custom_id":"row-3","error":"Not sent"}
            ]}"""
        )
        val prompts = mapOf("row-1" to "one", "row-2" to "two", "row-3" to "three")
        assertEquals(listOf(false, true, true), output.map { it.failed })
        assertEquals("three", failedBatchDraft(output, prompts))
        assertEquals("three", failedBatchDraft(output, prompts - "row-2"))
        assertNull(failedBatchDraft(output.take(2), prompts))
        assertNull(failedBatchDraft(output, prompts - "row-3"))
        assertEquals("two", output[1].retryPrompt(prompts))
        assertNull(output[0].retryPrompt(prompts))
    }

    @Test
    fun responsesApiExtractsOnlyAssistantTextAndPreservesIncompleteOutput() {
        val items = """[
            {"type":"reasoning","content":[{"type":"output_text","text":"hidden"}]},
            {"type":"message","role":"user","content":[{"type":"output_text","text":"prompt"}]},
            {"type":"message","role":"assistant","content":[
                {"type":"output_text","text":"positive"},
                {"type":"tool_result","text":"private"},
                {"type":"output_text","text":"verified"}
            ]}
        ]"""
        val rows = batchOutputs(
            """{"results":[
                {"custom_id":"row-1","response":{"body":{"output":$items}}},
                {"custom_id":"row-2","response":{"body":{"status":"incomplete","output":$items}}},
                {"custom_id":"row-3","response":{"body":{"output":[{"type":"function_call","arguments":"hidden"}]}}}
            ]}"""
        )
        assertTrue(rows[0].ready)
        assertEquals("positive\nverified", rows[0].text)
        assertTrue(rows[1].incomplete && rows[1].checkUsage)
        assertEquals(rows[0].text, rows[1].partialAnswer)
        assertFalse(rows[2].ready)
        assertFalse(rows[2].text.contains("hidden"))
    }

    @Test
    fun incompleteAndUnknownAnswersDoNotEnterBulkRetryOrReadyExports() {
        val data = """{"results":[
            {"custom_id":"row-1","response":{"choices":[{"message":{"content":"Half an answer"},"finish_reason":"length"}]}},
            {"custom_id":"row-2","response":{"body":{"status":"incomplete","output_text":"Also partial"}}},
            {"custom_id":"row-3","error":"Rate limit","rejected":true},
            {"custom_id":"row-4","error":"Never dispatched","not_sent":true},
            {"custom_id":"row-5","response":{"output_text":"Complete"}},
            {"custom_id":"row-6","response":{"output_text":"  "}},
            {"custom_id":"row-7","error":"Interrupted","check_usage":true}
        ]}"""
        val rows = batchOutputs(data)
        assertEquals(listOf("Incomplete", "Incomplete", "Rejected", "Not sent", "Ready", "Check usage", "Check usage"), rows.map { it.status })
        assertEquals("Half an answer", rows[0].partialAnswer)
        assertEquals("Also partial", rows[1].partialAnswer)
        assertEquals("row-3\nrow-4", failedBatchDraft(rows, rows.associate { it.id to it.id }))
        assertEquals(listOf("row-5"), rows.filter { it.ready }.map { it.id })
    }

    @Test
    fun filteredExportsKeepOnlyRequestedRowsAndTheirOwnResearchReferences() {
        val raw = """{"id":"job","debug":"private metadata","results":[
          {"custom_id":"row-1","response":"Keep this result"},
          {"custom_id":"row-2","error":"Do not export this"}
        ]}"""
        val sources = mapOf("row-1" to "Walls · v3 · https://example.org/brick", "row-2" to "Unrelated report")
        val selected = reviewBatchAnswers(batchOutputs(raw), emptyMap(), 0, sources).filter { it.ready }
        for (format in listOf(BatchOutputFormat.CSV, BatchOutputFormat.Markdown, BatchOutputFormat.JSON)) {
            val bytes = ByteArrayOutputStream()
            writeBatchOutputs(raw, selected, format, bytes)
            val saved = bytes.toByteArray().decodeToString()
            assertTrue(saved.contains("Keep this result"))
            assertTrue(saved.contains("https://example.org/brick"))
            assertFalse(saved.contains("Unrelated report"))
            assertFalse(saved.contains("Do not export"))
            assertFalse(saved.contains("private metadata"))
        }
        assertTrue(runCatching { batchExportJson(raw, selected + selected) }.isFailure)
        assertTrue(runCatching { batchExportJson(raw, listOf(selected.single().copy(id = "missing"))) }.isFailure)
    }

    @Test
    fun ambiguousHttpOutcomesAndTruncatedResponsesNeverGetSilentlyResubmitted() {
        val raw = """{"results":[
          {"custom_id":"row-1","response":{"status_code":408,"body":{"error":{"message":"Request timed out"}}}},
          {"custom_id":"row-2","response":{"status_code":503,"body":{"error":{"message":"Gateway unavailable"}}}},
          {"custom_id":"row-3","response":{"status_code":200,"body":{"choices":[{"finish_reason":"length","message":{"content":"A retained fragment"}}]}}}
        ]}"""
        val rows = batchOutputs(raw)
        assertTrue(rows.all { it.checkUsage && !it.ready })
        assertTrue(rows.last().text.contains("A retained fragment"))
        assertNull(failedBatchDraft(rows, rows.associate { it.id to "Retry" }))
    }

    @Test
    fun plainStringsAndWrappedHttpErrorsStayDistinct() {
        val rows = batchOutputs(
            """{"results":[{"custom_id":"row-1","response":"null"},{"custom_id":"row-2","response":{"status_code":429,"body":{"error":{"message":"Rate limited"}}}}]}"""
        )
        assertEquals(BatchOutput("row-1", "null", false), rows.first())
        assertEquals(BatchOutput("row-2", "Rate limited", true), rows.last())
    }

    @Test
    fun providerGenerationErrorsPreservePartialOutputWithoutChangingTransportCounts() {
        val status = OpenRouterBatchClient("test").parseBatchStatus(
            """{"id":"job","status":"completed","request_counts":{"total":3,"completed":3,"failed":0},"results":[
                {"custom_id":"row-1","response":{"status_code":200,"body":{"choices":[{"message":{"content":"partial"},"finish_reason":"error"}]}}},
                {"custom_id":"row-2","response":{"status_code":200,"body":{"status":"failed"}}},
                {"custom_id":"row-3","response":{"status_code":200,"body":{"choices":[{"message":{"content":[{"type":"text","text":"Complete"}]}}]}}}
            ]}"""
        )
        val rows = batchOutputs(requireNotNull(status.exportJson(status.meta)))
        assertEquals(listOf(true, true, false), rows.map { it.failed })
        assertEquals(listOf(true, true, false), rows.map { it.checkUsage })
        assertTrue(rows.first().text.contains("partial"))
        assertEquals("Complete", rows.last().text)
        assertNull(failedBatchDraft(rows, mapOf("row-1" to "first", "row-2" to "second")))
    }

    @Test
    fun countedWrapperErrorsMakeItThroughVerificationAndRetrySelection() {
        val client = OpenRouterBatchClient("fixture")
        val status = client.parseBatchStatus(
            """{"id":"job","status":"completed","request_counts":{"total":2,"completed":1,"failed":1},"results":[
                {"custom_id":"row-1","response":{"status_code":429,"body":{"error":{"message":"Busy"}}}},
                {"custom_id":"row-2","response":{"status_code":200,"body":{"output_text":"Done"}}}
            ]}"""
        )
        val rows = batchOutputs(requireNotNull(status.exportJson(status.meta)))
        assertEquals(listOf(true, false), rows.map { it.failed })
        assertEquals("first", failedBatchDraft(rows, mapOf("row-1" to "first", "row-2" to "second")))
        assertNull(status.exportJson(status.meta.copy(failedRequests = 2)))
    }

    @Test
    fun textAndQuotedCsvPreservePromptBoundaries() {
        val csv = "\uFEFFindex,prompt\r\n1,\"Hello, \"\"earth\"\"\"\r\n2,\"One\nrequest\"\r\n3,\r\n"
        val table = batchReadTable(csv.byteInputStream(), "csv")
        assertEquals(2, table.width)
        assertEquals(listOf("Hello, \"earth\"", "One\u2028request"), table.column(1, true))
        assertEquals(listOf("1", "2", "3"), table.column(0, true))
        assertEquals(listOf("Å", "B"), batchReadTable("Å\n \nB".byteInputStream(), "txt").column(0, false))
        assertTrue(runCatching { batchReadTable("\"unterminated".byteInputStream(), "csv") }.isFailure)
        assertTrue(runCatching { batchReadTable("x\n".repeat(10_001).byteInputStream(), "txt") }.isFailure)
    }

    private fun workbook(sheet: String): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            zip.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
            zip.write(sheet.toByteArray())
            zip.putNextEntry(ZipEntry("xl/sharedStrings.xml"))
            zip.write("<sst><si><t>prompt</t></si><si><r><t>Two </t></r><r><t>words</t></r></si></sst>".toByteArray())
        }
        return bytes.toByteArray()
    }

    @Test
    fun sparseWorksheetAndRichStringsDoNotExecuteFormulas() {
        val book = workbook(
            """<worksheet><sheetData>
               <row><c r="B1" t="s"><v>0</v></c></row>
               <row><c r="B2" t="s"><v>1</v></c></row>
               <row><c r="B3" t="inlineStr"><is><t>Third&#10;cell</t></is></c></row>
               <row><c r="B4"><f>1+1</f><v>2</v></c></row>
               </sheetData></worksheet>"""
        )
        val table = batchReadTable(book.inputStream(), "xlsx")
        assertTrue(table.fromSheet)
        assertEquals(emptyList<String>(), table.column(0, false))
        assertEquals(listOf("Two words", "Third\u2028cell"), table.column(1, true))
        val illegal = workbook("<!DOCTYPE worksheet><worksheet/>")
        assertTrue(runCatching { batchReadTable(illegal.inputStream(), "xlsx") }.isFailure)
    }

    @Test
    fun exportsPreserveProviderJsonAndEscapeUntrustedDocumentText() {
        val rows = batchOutputs(fixture)
        fun export(type: BatchOutputFormat, data: List<BatchOutput> = rows): ByteArray {
            val output = ByteArrayOutputStream()
            writeBatchOutputs(fixture, data, type, output)
            return output.toByteArray()
        }
        assertEquals(fixture, export(BatchOutputFormat.JSON).decodeToString())
        assertTrue(export(BatchOutputFormat.Markdown).decodeToString().contains("R&amp;D &lt;test&gt;"))
        val csv = export(BatchOutputFormat.CSV, listOf(BatchOutput("row-1", "=SUM(1,2) \"x\"", false)))
        assertEquals(listOf("'=SUM(1,2) \"x\""), batchReadTable(csv.inputStream(), "csv").column(2, true))
        val word = mutableMapOf<String, String>()
        ZipInputStream(export(BatchOutputFormat.Word).inputStream()).use { zip ->
            while (true) {
                val name = zip.nextEntry?.name ?: break
                word[name] = zip.readBytes().decodeToString()
            }
        }
        assertTrue(word.keys.containsAll(listOf("[Content_Types].xml", "_rels/.rels", "word/document.xml")))
        assertTrue(word.getValue("word/document.xml").contains("R&amp;D &lt;test&gt;"))
        assertFalse(word.getValue("word/document.xml").contains("<test>"))
    }
}
