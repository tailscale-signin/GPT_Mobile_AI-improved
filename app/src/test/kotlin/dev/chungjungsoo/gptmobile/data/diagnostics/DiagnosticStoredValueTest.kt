package dev.chungjungsoo.gptmobile.data.diagnostics

import dev.chungjungsoo.gptmobile.data.chat.ArchivedTextCodec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticStoredValueTest {
    @Test fun encodedToolArgumentStringsKeepTheirWireTypesInExportedEvidence() {
        val arguments = Json.parseToJsonElement("""{"action":"names","names":"[\"read_recovery_context\"]","nested":"{\"items\":[1,true,null]}"}""")
        val projected = diagnosticStoredValue(arguments.toString(), 4096) { error(it) }
        assertEquals(arguments, projected)
        assertEquals(arguments, redactChatDebugData(projected))
        assertSame(arguments, DiagnosticValueProjector(4096) { error(it) }.element(arguments))
        val typed = Json.parseToJsonElement("""{"names":["read_recovery_context"]}""")
        assertEquals(typed, diagnosticStoredValue(typed.toString(), 4096) { error(it) })
    }

    @Test fun unchangedEmbeddedJsonRetainsItsExactStringBytesThroughProjectionAndRedaction() {
        val embedded = "  { \"path\" : \"a\\/b\", \"values\" : [ 1, true, null ], \"unicode\" : \"\\u0061\" }  "
        val source = JsonObject(mapOf("arguments" to JsonPrimitive(embedded), "array" to JsonArray(listOf(JsonPrimitive(" [ \"reader\" ] ")))))
        val projected = diagnosticStoredValue(source.toString(), 8192) { error(it) }
        assertEquals(source, projected)
        val safe = redactChatDebugData(projected)
        assertSame(projected, safe)
        assertEquals(source, safe)
        assertEquals(embedded, ((safe as JsonObject).getValue("arguments") as JsonPrimitive).content)
    }

    @Test fun retainedJsonStringCharactersShareTheRowBudgetAcrossCells() {
        val embedded = "[" + " ".repeat(100) + "1" + " ".repeat(100) + "]"
        val source = JsonObject(mapOf("payload" to JsonPrimitive(embedded)))
        val omissions = mutableListOf<String>()
        val projector = DiagnosticValueProjector(300, omissions::add)
        assertEquals(source, projector.text(source.toString()))
        assertTrue(projector.text(source.toString()).toString().contains("omitted"))
        assertEquals(listOf("RECORD_CHARACTER_LIMIT"), omissions)

        val exact = DiagnosticValueProjector(embedded.length * 2) { error(it) }
        assertEquals(JsonPrimitive(embedded), exact.element(JsonPrimitive(embedded)))
        assertEquals(JsonPrimitive(embedded), exact.element(JsonPrimitive(embedded)))
    }

    @Test fun retainedJsonStringArrayAndArchiveExpansionKeepTheAggregateCharacterBound() {
        val embedded = "[" + " ".repeat(300) + "1" + " ".repeat(300) + "]"
        val archive = ArchivedTextCodec.encode(embedded)
        assertTrue(archive.startsWith(ArchivedTextCodec.PREFIX))
        for (value in listOf(embedded, archive)) {
            val omissions = mutableListOf<String>()
            val source = JsonArray(listOf(JsonPrimitive(value), JsonPrimitive(value)))
            val projector = DiagnosticValueProjector(900, omissions::add)
            val projected = projector.element(source) as JsonArray
            assertEquals(JsonPrimitive(embedded), projected.first())
            assertTrue(projected.last().toString().contains("omitted"))
            assertFalse(projector.complete)
            assertEquals(listOf(if (value == archive) "ARCHIVE_EXPANSION_LIMIT" else "RECORD_CHARACTER_LIMIT"), omissions)
            assertFalse(projected.toString().contains(ArchivedTextCodec.PREFIX))
        }
        val exact = DiagnosticValueProjector(embedded.length * 2) { error(it) }
        assertEquals(
            JsonArray(listOf(JsonPrimitive(embedded), JsonPrimitive(embedded))),
            exact.element(JsonArray(listOf(JsonPrimitive(archive), JsonPrimitive(archive))))
        )
    }

    @Test fun embeddedJsonStringsRemainStringsWhileNestedCredentialsAreRedacted() {
        val secret = "configured-secret-that-needs-redaction"
        val nested = JsonObject(mapOf("authorization" to JsonPrimitive("Bearer private-value"), "names" to JsonPrimitive("[\"$secret\"]")))
        val source = JsonObject(mapOf("payload" to JsonPrimitive(nested.toString()), "array" to JsonArray(listOf(JsonPrimitive(nested.toString())))))
        val projected = diagnosticStoredValue(source.toString(), 8192) { error(it) }
        assertEquals(source, projected)
        val safe = redactChatDebugData(projected, listOf(secret)) as JsonObject
        val payload = safe.getValue("payload") as JsonPrimitive
        assertTrue(payload.isString)
        val decoded = Json.parseToJsonElement(payload.content) as JsonObject
        assertTrue((decoded.getValue("names") as JsonPrimitive).isString)
        assertEquals(JsonPrimitive("[redacted]"), decoded["authorization"])
        assertTrue(((safe.getValue("array") as JsonArray).single() as JsonPrimitive).isString)
        assertFalse(safe.toString().contains(secret))
        assertFalse(safe.toString().contains("private-value"))
    }

    @Test fun archivedJsonInsideAStringPreservesItsDecodedStringBoundary() {
        val secret = "configured-secret-that-needs-redaction"
        val payload = JsonObject(mapOf("token" to JsonPrimitive(secret), "evidence" to JsonPrimitive("retained evidence ".repeat(100))))
        val archive = ArchivedTextCodec.encode(payload.toString())
        assertTrue(archive.startsWith(ArchivedTextCodec.PREFIX))
        val source = JsonObject(mapOf("payload" to JsonPrimitive(archive)))
        val projected = diagnosticStoredValue(source.toString(), 8192) { error(it) } as JsonObject
        assertEquals(JsonPrimitive(payload.toString()), projected["payload"])
        val safe = redactChatDebugData(projected, listOf(secret)).toString()
        assertFalse(safe.contains(ArchivedTextCodec.PREFIX))
        assertFalse(safe.contains(secret))
        assertTrue(safe.contains("retained evidence"))
        assertEquals(payload, diagnosticStoredValue(archive, 8192) { error(it) })
    }

    @Test fun nestedStringProjectionKeepsMalformedTextAndEnforcesDepthAndNodeLimits() {
        val malformed = JsonObject(mapOf("names" to JsonPrimitive("[\"reader\"")))
        assertEquals(malformed, diagnosticStoredValue(malformed.toString(), 4096) { error(it) })
        for ((text, reason) in listOf(
            "[".repeat(30) + "0" + "]".repeat(30) to "NESTED_DIAGNOSTIC_DEPTH_LIMIT",
            List(65_536) { "null" }.joinToString(",", "[", "]") to "DIAGNOSTIC_NODE_LIMIT"
        )) {
            val omissions = mutableListOf<String>()
            val source = JsonObject(mapOf("payload" to JsonPrimitive(text)))
            val projected = diagnosticStoredValue(source.toString(), 1_048_576, omissions::add) as JsonObject
            assertTrue((projected.getValue("payload") as JsonPrimitive).isString)
            assertTrue(projected.toString().contains("omitted"))
            assertEquals(listOf(reason), omissions)
        }
    }

    @Test fun nestedArchivesAreDecodedBeforeCredentialRedaction() {
        val secret = "configured-secret-that-needs-redaction"
        val archive = ArchivedTextCodec.encode("Safe evidence " + "x".repeat(600) + " $secret")
        assertTrue(archive.startsWith(ArchivedTextCodec.PREFIX))
        val source = JsonObject(mapOf("timeline" to JsonArray(listOf(JsonObject(mapOf("text" to JsonPrimitive(archive)))))))
        val omissions = mutableListOf<String>()
        val projected = diagnosticStoredValue(source.toString(), 4096, omissions::add)
        val safe = redactChatDebugData(projected, listOf(secret)).toString()
        assertFalse(safe.contains(ArchivedTextCodec.PREFIX))
        assertFalse(safe.contains(secret))
        assertTrue(safe.contains("Safe evidence"))
        assertTrue(omissions.isEmpty())
    }

    @Test fun expansionBudgetIsSharedAcrossAllNestedValues() {
        val archive = ArchivedTextCodec.encode("x".repeat(700))
        val source = JsonArray(listOf(JsonPrimitive(archive), JsonPrimitive(archive)))
        val omissions = mutableListOf<String>()
        val projected = diagnosticStoredValue(source.toString(), 1024, omissions::add).toString()
        assertFalse(projected.contains(ArchivedTextCodec.PREFIX))
        assertTrue(omissions.contains("ARCHIVE_EXPANSION_LIMIT"))
        assertTrue(projected.length < 1200)
    }

    @Test fun expansionBudgetIsSharedAcrossDatabaseCells() {
        val archive = ArchivedTextCodec.encode("x".repeat(700))
        val omissions = mutableListOf<String>()
        val projector = DiagnosticValueProjector(1024, omissions::add)
        assertEquals("x".repeat(700), (projector.text(archive) as JsonPrimitive).content)
        assertTrue(projector.text(archive).toString().contains("omitted"))
        assertTrue(omissions.contains("ARCHIVE_EXPANSION_LIMIT"))
    }

    @Test fun malformedOrOversizedArchivesNeverEscapeAsEncodedData() {
        val cases = listOf(
            ArchivedTextCodec.PREFIX + "999999999:not-base64",
            ArchivedTextCodec.PREFIX + "500:not-base64",
            "wrapper text " + ArchivedTextCodec.PREFIX + "500:hidden"
        )
        cases.forEach { source ->
            val omissions = mutableListOf<String>()
            val result = diagnosticStoredValue(source, 1024, omissions::add).toString()
            assertFalse(result.contains(ArchivedTextCodec.PREFIX))
            assertTrue(omissions.isNotEmpty())
        }
    }

    @Test fun encodedFieldNamesAreNotExported() {
        val archive = ArchivedTextCodec.encode("secret ".repeat(100))
        val omissions = mutableListOf<String>()
        val result = diagnosticStoredValue(JsonObject(mapOf(archive to JsonPrimitive("data"))).toString(), 4096, omissions::add)
        assertFalse(result.toString().contains(ArchivedTextCodec.PREFIX))
        assertTrue(omissions.contains("ARCHIVED_FIELD_NAME_NOT_EXPORTED"))
    }

    @Test fun pathologicalDepthIsRejectedBeforeTreeParsing() {
        val omissions = mutableListOf<String>()
        val value = "[".repeat(5000) + "0" + "]".repeat(5000)
        val result = diagnosticStoredValue(value, 16 * 1024, omissions::add)
        assertTrue(result.toString().contains("omitted"))
        assertEquals(listOf("NESTED_DIAGNOSTIC_DEPTH_LIMIT"), omissions)
    }

    @Test fun largeStructuredTimelinesSurvivePlainAndArchivedProjection() {
        val source = JsonArray(
            List(6000) { index ->
                JsonObject(mapOf("tool" to JsonPrimitive("read"), "receipt" to JsonPrimitive(index)))
            }
        )
        val text = source.toString()
        val archive = ArchivedTextCodec.encode(text)
        assertTrue(archive.startsWith(ArchivedTextCodec.PREFIX))
        listOf(text, archive).forEach { stored ->
            val omissions = mutableListOf<String>()
            val projected = diagnosticStoredValue(stored, 1_048_576, omissions::add)
            assertEquals(source, projected)
            assertTrue(omissions.isEmpty())
        }
    }

    @Test fun shapeBudgetCountsValuesWithoutChargingKeysSeparatorsOrQuotedPunctuation() {
        val source = """{"quoted:key":"punctuation:,[{\"\\","values":[true,-12.3e+4,null]}"""
        Json.parseToJsonElement(source)
        assertNull(diagnosticJsonShapeFailure(source, maximumNodes = 6, maximumDepth = 2))
        assertEquals("DIAGNOSTIC_NODE_LIMIT", diagnosticJsonShapeFailure(source, maximumNodes = 5))
        assertEquals("NESTED_DIAGNOSTIC_DEPTH_LIMIT", diagnosticJsonShapeFailure(source, maximumDepth = 1))
    }

    @Test fun denseValuesStillHaveAnExplicitNodeBudgetBeforeParsing() {
        val omissions = mutableListOf<String>()
        val source = List(65_536) { "null" }.joinToString(",", "[", "]")
        val projected = diagnosticStoredValue(source, 1_048_576, omissions::add)
        assertEquals(listOf("DIAGNOSTIC_NODE_LIMIT"), omissions)
        assertTrue(projected.toString().contains("omitted"))
    }

    @Test fun alreadyProjectedTreesAreReusedAndBudgetTruncationKeepsOnlyProcessedFields() {
        val source = Json.parseToJsonElement("""{"first":"1234","nested":[true,2,{"value":"text"}]}""")
        assertSame(source, DiagnosticValueProjector(4096) { error(it) }.element(source))
        val omissions = mutableListOf<String>()
        val limited = DiagnosticValueProjector(12, omissions::add).element(source)
        assertEquals(Json.parseToJsonElement("""{"first":"1234"}"""), limited)
        assertEquals(listOf("DIAGNOSTIC_NODE_OR_CHARACTER_LIMIT"), omissions)
    }
}
