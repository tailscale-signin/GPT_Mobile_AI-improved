package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** JVM name and explicit type observations from the source index's comment/string-masked code. */
internal object PhoneJvmSourceMetadata {
    private const val IDENTIFIER = "[A-Za-z_$][A-Za-z_0-9$]*"
    private const val QUALIFIED = "$IDENTIFIER(?:\\.$IDENTIFIER)*"
    private const val TYPE = "$QUALIFIED(?:\\s*<[^;{}()\\n]{1,160}>)?(?:\\[\\])?\\??"
    private val packageDeclaration = Regex("(?m)^[ \\t]*package[ \\t]+($QUALIFIED)[ \\t]*;?")
    private val importDeclaration = Regex("(?m)^[ \\t]*import[ \\t]+(?:(static)[ \\t]+)?($QUALIFIED(?:\\.\\*)?)(?:[ \\t]+as[ \\t]+($IDENTIFIER))?[ \\t]*;?")
    private val kotlinParameter = Regex("\\b($IDENTIFIER)\\s*:\\s*($TYPE)")
    private val javaParameter = Regex("[(,]\\s*(?:final\\s+)?($TYPE)\\s+($IDENTIFIER)\\b")
    private val kotlinLocal = Regex("\\b(?:val|var)\\s+($IDENTIFIER)(?:\\s*:\\s*($TYPE))?")
    private val receiver = Regex("($QUALIFIED)\\s*(?:\\?\\.|\\.|::)$")

    fun receiver(prefix: String): String? = receiver.find(prefix)?.groupValues?.get(1)

    fun documentation(source: String, declarationLineStart: Int): String {
        val prefix = source.substring((declarationLineStart - 4096).coerceAtLeast(0), declarationLineStart).trimEnd()
        if (!prefix.endsWith("*/")) return ""
        val start = prefix.lastIndexOf("/**")
        if (start < 0) return ""
        return prefix.substring(start + 3, prefix.length - 2).lineSequence()
            .map { it.trim().removePrefix("*").trim() }.takeWhile { !it.startsWith('@') }
            .joinToString(" ").trim().take(320)
    }

    fun build(code: String, definitions: List<JsonObject>, calls: List<JsonObject>, checkpoint: () -> Unit): JsonObject {
        val bindings = mutableMapOf<String, MutableList<Binding>>()
        val blocks = mutableMapOf<Int, Block>()
        val open = ArrayDeque<Int>()
        val lineStarts = mutableListOf(0)
        code.forEachIndexed { offset, c ->
            if (offset % 1024 == 0) checkpoint()
            if (c == '\n') lineStarts += offset + 1
            if (c == '{' && open.size < 10_000) open.addLast(offset)
            if (c == '}' && open.isNotEmpty() && blocks.size < 50_000) {
                val start = open.removeLast()
                blocks[start] = Block(start, offset, open.lastOrNull())
            }
        }
        val blockStarts = blocks.keys.sorted()
        fun bind(name: String, type: String, start: Int, end: Int) {
            bindings.getOrPut(name) { mutableListOf() }.takeIf { it.size < 256 }?.add(Binding(type, start, end))
        }
        for (definition in definitions.filter { it.text("kind") == "function" }) {
            checkpoint()
            val start = definition.number("start_offset")
            val body = definition.number("body_offset").coerceIn(start, minOf(code.length, start + 1500))
            val end = definition.number("end_offset").coerceAtMost(code.length)
            val header = code.substring(start, body)
            kotlinParameter.findAll(header).forEach { bind(it.groupValues[1], it.groupValues[2], start, end) }
            javaParameter.findAll(header).forEach { bind(it.groupValues[2], it.groupValues[1], start, end) }
        }
        // An untyped shadow blocks an outer annotated binding too. No inferred receiver type
        // is invented from a variable name, constructor spelling or an unrelated source file.
        kotlinLocal.findAll(code).take(6000).forEach { match ->
            checkpoint()
            val found = blockStarts.binarySearch(match.range.first)
            val before = if (found >= 0) found else -found - 2
            var scope = blockStarts.getOrNull(before)?.let(blocks::get)
            while (scope != null && match.range.first >= scope.end) scope = scope.parent?.let(blocks::get)
            bind(match.groupValues[1], match.groupValues[2], match.range.first, scope?.end ?: code.length)
        }
        val enrichedCalls = calls.map { call ->
            checkpoint()
            val receiverName = call.text("receiver")
            val offset = call.number("offset")
            val binding = bindings[receiverName].orEmpty().filter { offset in it.start until it.end }.maxByOrNull { it.start }
            if (binding?.type.isNullOrBlank()) call else JsonObject(call + mapOf("receiver_type" to JsonPrimitive(requireNotNull(binding).type), "receiver_type_scope" to JsonPrimitive("EXPLICIT_LEXICAL_ANNOTATION")))
        }
        return buildJsonObject {
            put("package_name", packageDeclaration.find(code)?.groupValues?.get(1).orEmpty())
            put("jvm_resolution", "BOUNDED_LEXICAL_NAMES")
            put(
                "jvm_imports",
                JsonArray(
                    importDeclaration.findAll(code).take(1000).map { match ->
                        checkpoint()
                        buildJsonObject {
                            put("name", match.groupValues[2])
                            put("alias", match.groupValues[3])
                            put("static", match.groupValues[1].isNotBlank())
                            put("wildcard", match.groupValues[2].endsWith(".*"))
                            val line = lineStarts.binarySearch(match.range.first)
                            put("line", if (line >= 0) line + 1 else -line - 1)
                        }
                    }.toList()
                )
            )
            put("calls", JsonArray(enrichedCalls))
            put("documentation", definitions.map { it.text("documentation") }.filter(String::isNotBlank).distinct().take(6).joinToString(" ").take(1200))
        }
    }

    private data class Binding(val type: String, val start: Int, val end: Int)
    private data class Block(val start: Int, val end: Int, val parent: Int?)
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.intOrNull ?: 0
}
