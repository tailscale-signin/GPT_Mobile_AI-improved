package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.text.StaticLayout
import android.text.TextPaint
import dev.chungjungsoo.gptmobile.data.openrouter.batchAnswerIncomplete
import dev.chungjungsoo.gptmobile.data.openrouter.batchAnswerIssue
import dev.chungjungsoo.gptmobile.data.openrouter.batchAnswerText
import dev.chungjungsoo.gptmobile.data.openrouter.batchResponseFailed
import java.io.FilterOutputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal data class BatchOutput(
    val id: String,
    val text: String,
    val failed: Boolean,
    val checkUsage: Boolean = false,
    val incomplete: Boolean = false,
    val source: String? = null,
    val advice: String? = null,
    val unsent: Boolean = false,
    val rejected: Boolean = false,
    val partialAnswer: String? = null
) {
    val status: String
        get() = when {
            incomplete -> "Incomplete"
            checkUsage -> "Check usage"
            unsent -> "Not sent"
            rejected -> "Rejected"
            failed -> "Failed"
            advice != null -> "Review"
            else -> "Ready"
        }

    val ready get() = !failed && advice == null
    val notes get() = listOfNotNull(advice, source).joinToString(" · ")
}

private fun JsonElement.readable(): String = when (this) {
    is JsonPrimitive -> content
    is JsonArray -> joinToString("\n") { (it as? JsonObject)?.get("text")?.toStringValue() ?: it.toStringValue() }
    else -> toString()
}

private fun JsonElement.toStringValue() = (this as? JsonPrimitive)?.content ?: toString()

/** Responses API batches may contain reasoning, tools and messages. Display only assistant output text. */
private fun JsonObject.responseMessageText(): JsonPrimitive? {
    val items = this["output"] as? JsonArray ?: return null
    val text = buildList<String> {
        for (item in items) {
            val message = item as? JsonObject ?: continue
            if (message["type"] != JsonPrimitive("message")) continue
            if ("role" in message && message["role"] != JsonPrimitive("assistant")) continue
            val content = message["content"] as? JsonArray ?: continue
            for (value in content) {
                val part = value as? JsonObject ?: continue
                if (part["type"] != JsonPrimitive("output_text")) continue
                val fragment = part["text"] as? JsonPrimitive ?: continue
                if (fragment.isString && fragment.content.isNotBlank()) add(fragment.content)
            }
        }
    }
    return if (text.isEmpty()) null else JsonPrimitive(text.joinToString("\n"))
}

/** Consume only the already validated output of BatchStatusResponse.exportJson. */
internal fun batchOutputs(raw: String): List<BatchOutput> {
    val rows = (Json.parseToJsonElement(raw) as JsonObject).getValue("results") as JsonArray
    require(rows.isNotEmpty())
    val ids = hashSetOf<String>()
    return rows.map { element ->
        val row = element as JsonObject
        val id = (row.getValue("custom_id") as JsonPrimitive).content
        require(id.isNotBlank() && ids.add(id))
        val response = row["response"]?.takeUnless { it == JsonNull }
        val error = row["error"]?.takeUnless { it == JsonNull }
        require((response == null) != (error == null))
        val envelope = response as? JsonObject
        val body = (envelope?.get("body") as? JsonObject) ?: envelope
        val nested = body?.get("error")?.takeUnless { it == JsonNull }
        val failure = error ?: nested ?: envelope?.get("error")?.takeUnless { it == JsonNull }
        val choice = (body?.get("choices") as? JsonArray)?.firstOrNull() as? JsonObject
        val content = (choice?.get("message") as? JsonObject)?.get("content")?.takeUnless { it == JsonNull }
            ?: choice?.get("text")?.takeUnless { it == JsonNull }
            ?: body?.get("output_text")?.takeUnless { it == JsonNull }
            ?: body?.get("content")?.takeUnless { it == JsonNull }
            ?: body?.responseMessageText()
        // A transport success can still be unfinished. Keep the original receipt and text intact.
        val incomplete = body != null && batchAnswerIncomplete(body)
        val issue = when {
            incomplete -> "Incomplete answer. Check usage before continuing."
            body != null && failure == null && content == null -> batchAnswerIssue(body) ?: "No usable answer was returned."
            failure == null && (content ?: response)?.readable()?.isBlank() == true -> "Empty answer."
            else -> body?.let { batchAnswerIssue(it) }
        }
        val partial = if (issue != null || failure != null) {
            body?.let { batchAnswerText(it) } ?: content?.readable()?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        val detail = (failure as? JsonObject)?.get("message") ?: failure
        val text = detail?.readable() ?: issue ?: (content ?: requireNotNull(response)).readable()
        val failed = error != null || batchResponseFailed(response) || issue != null
        val status = (envelope?.get("status_code") as? JsonPrimitive)?.content?.toIntOrNull()
        val checkUsage = issue != null || partial != null || row["check_usage"] == JsonPrimitive(true) || status == 408 || (status != null && status >= 500)
        val display = if (partial == null) text else "$text\n\nPartial answer\n$partial"
        BatchOutput(
            id,
            display,
            failed,
            failed && checkUsage,
            incomplete = incomplete,
            unsent = failed && row["not_sent"] == JsonPrimitive(true),
            rejected = failed && row["rejected"] == JsonPrimitive(true),
            partialAnswer = partial.takeIf { incomplete }
        )
    }.sortedBy { it.id.removePrefix("row-").toIntOrNull() ?: Int.MAX_VALUE }
}

internal fun BatchOutput.retryPrompt(prompts: Map<String, String>): String? =
    prompts[id]?.takeIf { failed && it.isNotBlank() && '\n' !in it && '\r' !in it }

internal fun failedBatchDraft(outputs: List<BatchOutput>, prompts: Map<String, String>): String? {
    val failures = outputs.filter { it.failed && !it.checkUsage }
    if (failures.isEmpty()) return null
    return failures.map { it.retryPrompt(prompts) ?: return null }.joinToString("\n")
}

internal enum class BatchOutputFormat(val extension: String, val mime: String) {
    JSON("json", "application/json"),
    CSV("csv", "text/csv"),
    Markdown("md", "text/markdown"),
    Word("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    PDF("pdf", "application/pdf")
}

private fun csvCell(value: String): String {
    val prefix = if (value.trimStart().firstOrNull()?.let { it in "=+-@" } == true) "'" else ""
    return "\"" + prefix + value.replace("\"", "\"\"") + "\""
}

private fun safeMarkdown(value: String): String =
    value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

/** A subset export must never include excluded rows or unrelated top-level provider metadata. */
internal fun batchExportJson(raw: String, rows: List<BatchOutput>): String {
    val envelope = Json.parseToJsonElement(raw) as JsonObject
    val full = envelope.getValue("results") as JsonArray
    val byId = full.associateBy { ((it as JsonObject).getValue("custom_id") as JsonPrimitive).content }
    require(byId.size == full.size && rows.isNotEmpty() && rows.map { it.id }.toSet().size == rows.size)
    require(rows.all { it.id in byId })
    if (rows.size == full.size && rows.none { it.source != null || it.advice != null }) return raw
    val selected = rows.map { row ->
        val original = byId.getValue(row.id) as JsonObject
        val fields = original.toMutableMap()
        fields["nexus_status"] = JsonPrimitive(row.status)
        row.source?.let { fields["nexus_research"] = JsonPrimitive(it) }
        row.advice?.let { fields["nexus_review"] = JsonPrimitive(it) }
        JsonObject(fields)
    }
    val result = if (rows.size == full.size) envelope.toMutableMap() else mutableMapOf<String, JsonElement>("partial" to JsonPrimitive(true))
    result["results"] = JsonArray(selected)
    return JsonObject(result).toString()
}

internal fun writeBatchOutputs(
    raw: String,
    rows: List<BatchOutput>,
    format: BatchOutputFormat,
    output: OutputStream
) {
    when (format) {
        BatchOutputFormat.JSON -> output.write(batchExportJson(raw, rows).toByteArray())
        BatchOutputFormat.CSV -> {
            val writer = output.bufferedWriter()
            writer.write("ID,Status,Result,Research,Review\r\n")
            for (row in rows) {
                writer.write("${csvCell(row.id)},${row.status},${csvCell(row.text)},${csvCell(row.source.orEmpty())},${csvCell(row.advice.orEmpty())}\r\n")
            }
            writer.flush()
        }
        BatchOutputFormat.Markdown -> {
            val writer = output.bufferedWriter()
            writer.write("# Batch results\n\n")
            for (row in rows) {
                writer.write("## ${safeMarkdown(row.id)} · ${row.status}\n\n")
                if (row.notes.isNotBlank()) writer.write("${safeMarkdown(row.notes)}\n\n")
                writer.write("${safeMarkdown(row.text)}\n\n")
            }
            writer.flush()
        }
        BatchOutputFormat.Word -> writeBatchWord(rows, output)
        BatchOutputFormat.PDF -> writeBatchPdf(rows, output)
    }
}

private fun writeBatchWord(rows: List<BatchOutput>, output: OutputStream) {
    val sink = object : FilterOutputStream(output) {
        override fun close() = flush()
        override fun write(bytes: ByteArray, off: Int, len: Int) = out.write(bytes, off, len)
    }
    ZipOutputStream(sink).use { zip ->
        fun write(text: String) = zip.write(text.toByteArray())
        fun begin(path: String) {
            zip.putNextEntry(ZipEntry(path))
            write("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        }
        begin("[Content_Types].xml")
        write(
            """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
            <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
            <Default Extension="xml" ContentType="application/xml"/>
            <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
            </Types>"""
        )
        begin("_rels/.rels")
        write(
            """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="main" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
            </Relationships>"""
        )
        begin("word/document.xml")
        write("""<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>""")
        fun paragraph(value: String, title: Boolean) {
            val escaped = value.filter { (it >= ' ' && it != '\uFFFF' && it != '\uFFFE') || it == '\t' }
                .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            write("<w:p><w:r>")
            if (title) write("""<w:rPr><w:b/><w:color w:val="12685D"/><w:sz w:val="30"/></w:rPr>""")
            write("""<w:t xml:space="preserve">$escaped</w:t></w:r></w:p>""")
        }
        paragraph("Batch results", true)
        for (row in rows) {
            paragraph("${row.id} · ${row.status}", true)
            if (row.notes.isNotBlank()) paragraph(row.notes, false)
            row.text.lineSequence().forEach { paragraph(it, false) }
        }
        write("</w:body></w:document>")
        zip.closeEntry()
    }
}

private fun writeBatchPdf(rows: List<BatchOutput>, output: OutputStream) {
    val doc = PdfDocument()
    try {
        val body = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f }
        val heading = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(18, 104, 93)
            textSize = 15f
            isFakeBoldText = true
        }
        var pageNumber = 0
        fun newPage(): PdfDocument.Page {
            check(pageNumber < 500) { "Too many pages" }
            return doc.startPage(PdfDocument.PageInfo.Builder(595, 842, ++pageNumber).create()).also {
                it.canvas.drawText("Batch results   /   $pageNumber", 40f, 45f, heading)
            }
        }
        var page: PdfDocument.Page? = null
        var y = 70
        fun block(value: String, paint: TextPaint) {
            val layout = StaticLayout.Builder.obtain(value, 0, value.length, paint, 515).setIncludePad(false).build()
            var line = 0
            while (line < layout.lineCount) {
                if (page == null) page = newPage()
                val current = checkNotNull(page)
                val top = layout.getLineTop(line)
                var end = line
                while (end < layout.lineCount && y + layout.getLineBottom(end) - top <= 800) end++
                if (end == line) {
                    check(y > 70)
                    doc.finishPage(current)
                    page = null
                    y = 70
                    continue
                }
                val height = layout.getLineBottom(end - 1) - top
                val canvas = current.canvas
                canvas.save()
                canvas.clipRect(40, y, 555, y + height)
                canvas.translate(40f, (y - top).toFloat())
                layout.draw(canvas)
                canvas.restore()
                y += height
                line = end
            }
            y += 10
        }
        try {
            for (row in rows) {
                block("${row.id} · ${row.status}", heading)
                if (row.notes.isNotBlank()) block(row.notes, body)
                block(row.text, body)
            }
        } finally {
            page?.let { doc.finishPage(it) }
        }
        doc.writeTo(output)
    } finally {
        doc.close()
    }
}
