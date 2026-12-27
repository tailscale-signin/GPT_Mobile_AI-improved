package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.util.Xml
import dev.chungjungsoo.gptmobile.data.openrouter.batchPromptRow
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipInputStream
import org.xmlpull.v1.XmlPullParser

private const val FILE_LIMIT = 4 * 1024 * 1024
private const val UNPACK_LIMIT = 12 * 1024 * 1024
private const val ROW_LIMIT = 10_000
private const val FIELD_LIMIT = 128

/** A selected spreadsheet cell represents one request, even when it contains line breaks. */
internal data class BatchTable(val rows: List<List<String>>, val fromSheet: Boolean = false) {
    val width = rows.maxOf { it.size }

    fun column(index: Int, skipHeader: Boolean): List<String> {
        require(index in 0 until width)
        return rows.asSequence().drop(if (skipHeader) 1 else 0)
            .mapNotNull { it.getOrNull(index) }
            .map { batchPromptRow(it.trim()) }
            .filter(String::isNotEmpty)
            .toList()
    }
}

private fun InputStream.bounded(limit: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val chunk = ByteArray(8192)
    while (true) {
        val count = read(chunk)
        if (count < 0) break
        require(count <= limit - out.size()) { "File is too large" }
        out.write(chunk, 0, count)
    }
    return out.toByteArray()
}

internal fun batchReadTable(stream: InputStream, extension: String): BatchTable {
    val bytes = stream.bounded(FILE_LIMIT)
    if (extension == "xlsx") return readWorkbook(bytes)
    val source = bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
    require('\u0000' !in source)
    val rows = when (extension) {
        "csv" -> parseCommaSeparated(source)
        "txt" -> source.lineSequence().filter { it.isNotBlank() }.take(ROW_LIMIT + 1).map { listOf(it) }.toList()
        else -> error("Unsupported format")
    }
    require(rows.size in 1..ROW_LIMIT)
    return BatchTable(rows)
}

private fun parseCommaSeparated(source: String): List<List<String>> {
    val rows = mutableListOf<List<String>>()
    var row = mutableListOf<String>()
    val field = StringBuilder()
    var quoted = false
    var closed = false
    var cells = 0
    fun endField() {
        cells++
        require(row.size < FIELD_LIMIT && cells <= 100_000)
        row.add(field.toString())
        field.clear()
        closed = false
    }
    fun endRow() {
        endField()
        if (row.any { it.isNotBlank() }) rows.add(row)
        require(rows.size <= ROW_LIMIT)
        row = mutableListOf()
    }
    var i = 0
    while (i < source.length) {
        val ch = source[i++]
        when {
            quoted && ch == '"' -> if (source.getOrNull(i) == '"') {
                field.append('"')
                i++
            } else {
                quoted = false
                closed = true
            }
            quoted -> field.append(ch)
            ch == ',' -> endField()
            ch == '\r' || ch == '\n' -> {
                if (ch == '\r' && source.getOrNull(i) == '\n') i++
                endRow()
            }
            closed -> error("Unexpected text after closing quote")
            ch == '"' -> {
                require(field.isEmpty())
                quoted = true
            }
            else -> field.append(ch)
        }
    }
    require(!quoted)
    endRow()
    return rows
}

// Consume a bounded amount of *all* expanded data, including irrelevant entries.
// The reader never extracts files, evaluates formulas, or resolves relationships.
private fun readWorkbook(bytes: ByteArray): BatchTable {
    var remaining = UNPACK_LIMIT
    var entries = 0
    var strings: ByteArray? = null
    var sheet: ByteArray? = null
    var sheetNumber = Int.MAX_VALUE
    val sheetPath = Regex("""xl/worksheets/sheet(\d+)\.xml""")
    ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        while (true) {
            val name = zip.nextEntry?.name ?: break
            entries++
            require(entries <= 1024)
            val data = zip.bounded(remaining)
            remaining -= data.size
            if (name == "xl/sharedStrings.xml") strings = data
            val number = sheetPath.matchEntire(name)?.groupValues?.get(1)?.toIntOrNull() ?: continue
            if (number < sheetNumber) {
                sheet = data
                sheetNumber = number
            }
        }
    }
    val shared = mutableListOf<String>()
    val content = StringBuilder()
    strings?.let { raw ->
        readTags(raw) { xml, start ->
            when (xml.name) {
                "si" -> if (start) {
                    content.clear()
                } else {
                    require(shared.size < 100_000)
                    shared.add(content.toString())
                }
                "t" -> if (start) content.append(xml.nextText())
            }
        }
    }
    val rows = mutableListOf<List<String>>()
    var row = mutableListOf<String>()
    var kind: String? = null
    var formula = false
    var cells = 0
    var characters = 0
    readTags(requireNotNull(sheet)) { xml, start ->
        when (xml.name) {
            "row" -> if (start) {
                row = mutableListOf()
            } else if (row.any { it.isNotBlank() }) {
                require(rows.size < ROW_LIMIT)
                rows.add(row)
            }
            "c" -> if (start) {
                content.clear()
                formula = false
                kind = xml.getAttributeValue(null, "t")
                val ref = xml.getAttributeValue(null, "r")
                val col = ref?.takeWhile { it in 'A'..'Z' }?.fold(0) { n, c ->
                    require(n <= FIELD_LIMIT)
                    n * 26 + (c - 'A') + 1
                } ?: (row.size + 1)
                require(col in (row.size + 1)..FIELD_LIMIT)
                while (row.size + 1 < col) row.add("")
            } else {
                cells++
                val value = when {
                    formula || kind == "e" -> ""
                    kind == "s" -> shared[content.toString().toInt()]
                    else -> content.toString()
                }
                characters += value.length
                require(cells <= 100_000 && characters <= FILE_LIMIT)
                row.add(value)
            }
            "f" -> if (start) formula = true
            "t", "v" -> if (start) content.append(xml.nextText())
        }
    }
    require(rows.isNotEmpty())
    return BatchTable(rows, fromSheet = true)
}

private fun readTags(data: ByteArray, consume: (XmlPullParser, Boolean) -> Unit) {
    val text = data.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
    require("<!DOCTYPE" !in text && "<!ENTITY" !in text)
    val xml = Xml.newPullParser()
    xml.setInput(text.reader())
    while (true) {
        when (xml.next()) {
            XmlPullParser.START_TAG -> {
                require(xml.depth <= 48)
                consume(xml, true)
            }
            XmlPullParser.END_TAG -> consume(xml, false)
            XmlPullParser.END_DOCUMENT -> return
        }
    }
}
