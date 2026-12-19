package dev.chungjungsoo.gptmobile.data.diagnostics

import dev.chungjungsoo.gptmobile.data.chat.ArchivedTextCodec
import java.io.IOException
import java.io.StringReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticJsonFragmentsTest {
    private val redactor = DiagnosticContentRedactor(DiagnosticContentMode.FULL_FORENSIC, listOf("fixture-credential-boundary"))

    @Test fun structuredFieldLargerThanRowLimitReconstructsEveryScalarAndContainer() = runBlocking {
        val original = buildJsonObject {
            put(
                "parts",
                JsonArray(
                    (0 until 600).map { index ->
                        buildJsonObject {
                            put("number", index)
                            put("body", "Unicode 漢😀 and quoted \\\" content ".repeat(5))
                            put("a/b~c", JsonArray(listOf(JsonPrimitive(true), JsonNull, JsonObject(emptyMap()))))
                        }
                    }
                )
            )
        }
        val rows = mutableListOf<JsonObject>()
        val result = DiagnosticJsonFragments.read(StringReader(original.toString()), "synthesis_snapshot", 4096, redactor::redact, rows::add)
        assertTrue(result.toString(), result.complete)
        assertTrue(original.toString().length > 100_000)
        assertEquals(rows.size, result.fragments)
        rows.forEachIndexed { index, row ->
            assertEquals(index, row.getValue("fragmentIndex").jsonPrimitive.int)
            assertEquals(DiagnosticRecordChunks.sha256(row.getValue("value").toString()), row.getValue("valueSha256").jsonPrimitive.content)
        }
        assertEquals(original, reconstruct(rows))
    }

    @Test fun credentialsAcrossInputReadsAndInsideArchivedScalarsAreRedactedBeforeEmission() = runBlocking {
        val archived = ArchivedTextCodec.encode("fixture-credential-boundary".repeat(900))
        assertTrue(archived.startsWith(ArchivedTextCodec.PREFIX))
        val original = buildJsonObject {
            put("body", "x".repeat(4055) + "fixture-credential-boundary")
            put("credential", "private-credential")
            put("archived", archived)
        }
        val rows = mutableListOf<JsonObject>()
        val result = DiagnosticJsonFragments.read(StringReader(original.toString()), "synthesis_snapshot", 65_536, redactor::redact, rows::add)
        assertTrue(result.toString(), result.complete)
        val text = rows.toString()
        assertFalse(text.contains("fixture-credential-boundary"))
        assertFalse(text.contains("private-credential"))
        assertFalse(text.contains(ArchivedTextCodec.PREFIX))
        assertTrue(text.contains("[redacted]"))
        assertEquals(JsonPrimitive("[redacted]"), (reconstruct(rows) as JsonObject)["credential"])
    }

    @Test fun oversizedOpaqueScalarMalformedAndDuplicateKeysNeverProduceACompleteField() = runBlocking {
        for ((source, reason) in listOf(
            "{\"body\":\"${"private".repeat(1000)}\"}" to "OVERSIZED_FIELD_SCALAR_LIMIT",
            "plain text" to "OVERSIZED_FIELD_READ_FAILED",
            "{\"a\":1,\"a\":2}" to "OVERSIZED_FIELD_OBJECT_LIMIT"
        )) {
            val rows = mutableListOf<JsonObject>()
            val result = DiagnosticJsonFragments.read(StringReader(source), "snapshot", 1024, redactor::redact, rows::add)
            assertFalse(result.toString(), result.complete)
            assertEquals(reason, result.failure)
            assertFalse(rows.toString().contains("private"))
        }
        val truncated = DiagnosticJsonFragments.read(StringReader("{\"a\":[1,2"), "snapshot", 1024, redactor::redact) {}
        assertFalse(truncated.complete)
    }

    @Test fun sinkBudgetAuthorityAndCancellationExceptionsRemainCaptureBoundaries() = runBlocking {
        for (failure in listOf(IOException("capture budget"), IllegalArgumentException("authority changed"), CancellationException("cancelled"), JavaHeapWorkDeferred())) {
            try {
                DiagnosticJsonFragments.read(StringReader("{\"a\":1}"), "snapshot", 1024, redactor::redact) { throw failure }
                throw AssertionError("The sink failure must propagate")
            } catch (actual: Exception) {
                assertSame(failure, actual)
            }
        }
    }

    private fun reconstruct(rows: List<JsonObject>): JsonElement {
        class Node(val kind: String, val value: JsonElement) {
            val children = linkedMapOf<String, Node>()
            fun json(): JsonElement = when (kind) {
                "OBJECT" -> JsonObject(children.mapValues { it.value.json() })
                "ARRAY" -> JsonArray(children.entries.sortedBy { it.key.toInt() }.map { it.value.json() })
                else -> value
            }
        }
        var root: Node? = null
        for (row in rows) {
            val path = row.getValue("pointer").jsonPrimitive.content.drop(1).split('/').drop(1).map { it.replace("~1", "/").replace("~0", "~") }
            val node = Node(row.getValue("nodeKind").jsonPrimitive.content, row.getValue("value"))
            if (path.isEmpty()) {
                root = node
            } else {
                var parent = requireNotNull(root)
                for (part in path.dropLast(1)) parent = parent.children.getValue(part)
                parent.children[path.last()] = node
            }
        }
        return requireNotNull(root).json()
    }
}
