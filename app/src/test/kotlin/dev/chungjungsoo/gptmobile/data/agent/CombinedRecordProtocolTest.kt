package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CombinedRecordProtocolTest {
    @Test fun eachContinuationCanUseAFenceWithoutResettingTheLogicalSequence() {
        val secondPacket = "```json\n" + passage(2, "Second saved paragraph.") + "\n```\n"
        for (cut in 0..secondPacket.length) {
            val first = protocol()
            first.accept(passage(1, "First saved paragraph."))
            first.continuationContext()
            first.accept(secondPacket.take(cut))
            val restored = protocol(first.checkpoint())
            restored.accept(secondPacket.drop(cut))
            assertNull("boundary $cut", restored.failureReason)
            assertEquals(2, restored.checkpoint().lastSequence)
            assertFalse(restored.checkpoint().ended)
            restored.continuationContext()
            restored.accept("```ndjson\n" + """{"type":"end","seq":3,"id":"END","lastSeq":2}""" + "\n```")
            assertNull(restored.failureReason)
            assertTrue(restored.checkpoint().ended)
        }
    }

    @Test fun continuationWrappersDoNotRelaxOrderOrReplayChecks() {
        for (invalid in listOf(passage(3, "Skipped one"), passage(1, "Rewritten"))) {
            val parser = protocol()
            parser.accept(passage(1, "Original"))
            parser.continuationContext()
            parser.accept("```json\n$invalid\n```\n")
            assertEquals(1, parser.checkpoint().lastSequence)
            assertTrue(parser.failureReason != null)
        }
    }

    @Test fun fencedJsonRecordsSurviveEveryTransportBoundaryAndCheckpointRestore() {
        val wire = "```jsonl\n" + passage(1, "Exact quoted text with { braces } and a backslash \\") + "\n" +
            """{"type":"end","seq":2,"id":"END","lastSeq":1}""" + "\n```"
        for (cut in 0..wire.length) {
            val first = protocol()
            first.accept(wire.take(cut))
            val restored = protocol(first.checkpoint())
            restored.accept(wire.drop(cut))
            assertNull("boundary $cut", restored.checkpoint().failure)
            assertTrue("boundary $cut", restored.checkpoint().ended)
            assertTrue("boundary $cut", restored.checkpoint().pending.isBlank())
        }
    }

    @Test fun proseOutsideRecordsIsStillRejected() {
        val parser = protocol()
        parser.accept("Here is the answer:\n" + passage(1, "Text"))
        assertEquals("INVALID_DELIVERY_RECORD", parser.checkpoint().failure)
        assertTrue(parser.checkpoint().records.isEmpty())
    }

    private fun protocol(state: CombinedRecordCheckpoint = CombinedRecordCheckpoint(snapshotDigest = "snapshot", revisionId = "revision")) =
        CombinedRecordProtocol(state, setOf("C1.1", "C1.2"), setOf("C1"), setOf("E1"), 100_000)

    private fun passage(sequence: Int, text: String, id: String = "P$sequence") = buildJsonObject {
        put("type", "passage")
        put("seq", sequence)
        put("id", id)
        put("text", text)
        put("claims", JsonArray(listOf(JsonPrimitive("C1.1"))))
        put("contributors", JsonArray(listOf(JsonPrimitive("C1"))))
        put("evidence", JsonArray(emptyList()))
    }.toString()

    @Test fun interruptedPortugalParagraphRestartsAtTheSameSequenceAfterSerialization() {
        val first = passage(1, "The Estado Novo preceded the democratic transition.")
        val middle = passage(2, "The colonial wars and the 1974 Carnation Revolution changed Portugal.")
        val cut = middle.indexOf("Carnation") + 4
        val parser = protocol()
        parser.accept(first + "\n" + middle.take(cut))
        val saved = Json.decodeFromString<CombinedRecordCheckpoint>(Json.encodeToString(parser.checkpoint()))
        assertEquals(1, saved.lastSequence)
        assertEquals(middle.take(cut), saved.pending)
        val resumed = protocol(saved)
        val context = resumed.continuationContext()
        assertTrue(context.contains("next_sequence\":2"))
        assertTrue(context.contains("1974"))
        resumed.accept(middle + "\n" + passage(3, "Portugal joined the European Communities in 1986."))
        resumed.accept("{\"type\":\"end\",\"seq\":4,\"id\":\"END\",\"lastSeq\":3}")
        assertEquals(listOf("P1", "P2", "P3", "END"), resumed.checkpoint().records.map { it.id })
        assertTrue(resumed.checkpoint().ended)
        assertNull(resumed.checkpoint().failure)
        assertEquals(saved.pending, resumed.checkpoint().recoveredFragments.single().raw)
    }

    @Test fun everyTransportBoundaryPreservesEscapesUnicodeAndExactRecordTextAcrossRestart() {
        val wire = passage(1, "  Quoted \"text\", backslash \\, newline\n and 🦋.  ")
        for (cut in 0..wire.length) {
            val initial = protocol()
            initial.accept(wire.take(cut))
            val saved = Json.decodeFromString<CombinedRecordCheckpoint>(Json.encodeToString(initial.checkpoint()))
            val resumed = protocol(saved)
            resumed.accept(wire.drop(cut))
            assertNull("boundary $cut", resumed.checkpoint().failure)
            assertEquals(protocol().also { it.accept(wire) }.checkpoint().records, resumed.checkpoint().records)
        }
    }

    @Test fun identicalReplayIsIgnoredButAChangedIdOrSequenceCannotRewriteCommittedContent() {
        val parser = protocol()
        val first = passage(1, "Preserve this paragraph.")
        assertEquals(1, parser.accept(first).size)
        assertTrue(parser.accept(first).isEmpty())
        val before = parser.checkpoint().records
        parser.accept(passage(1, "Changed paragraph."))
        assertEquals(before, parser.checkpoint().records)
        assertEquals("CONFLICTING_RECORD_REPLAY", parser.checkpoint().failure)
        assertTrue(parser.checkpoint().pending.contains("Changed paragraph"))
    }

    @Test fun gapsAndAnEarlyEndDoNotAdvanceTheCursor() {
        for (invalid in listOf(passage(2, "Skipped first"), "{\"type\":\"end\",\"seq\":1,\"id\":\"END\",\"lastSeq\":5}")) {
            val parser = protocol()
            parser.accept(invalid)
            assertEquals(0, parser.checkpoint().lastSequence)
            assertFalse(parser.checkpoint().ended)
            assertTrue(parser.checkpoint().failure != null)
            assertEquals(invalid, parser.checkpoint().pending)
        }
    }

    /** A finished answer of 1,990 words was once thrown away because of one wrong ID beside a paragraph. */
    @Test fun aWrongOrRepeatedReferenceIsDroppedWithoutLosingTheParagraph() {
        val parser = protocol()
        parser.accept(passage(1, "Kept paragraph.").replace("[\"C1.1\"]", "[\"C1.1\",\"C99.1\",\"C1.1\"]").replace("[\"C1\"]", "[\"C1\",\"C7\"]"))
        assertNull(parser.failureReason)
        val stored = Json.parseToJsonElement(parser.checkpoint().records.single().wire) as kotlinx.serialization.json.JsonObject
        assertEquals(JsonPrimitive("Kept paragraph."), stored["text"])
        assertEquals(JsonArray(listOf(JsonPrimitive("C1.1"))), stored["claims"])
        assertEquals(JsonArray(listOf(JsonPrimitive("C1"))), stored["contributors"])
        parser.accept("""{"type":"passage","seq":2,"id":"P2","text":"No lists at all."}""")
        parser.accept("""{"type":"decision","seq":3,"id":"D1","claim":"C99.9","disposition":"DROPPED","reason":"Unknown point"}""")
        parser.accept("""{"type":"end","seq":4,"id":"END","lastSeq":9}""")
        assertNull(parser.failureReason)
        assertTrue(parser.checkpoint().ended)
        val restored = protocol(Json.decodeFromString(Json.encodeToString(parser.checkpoint())))
        assertEquals("The saved records replay without a change", parser.checkpoint().records, restored.checkpoint().records)
    }

    @Test fun anUnknownSourceStaysVisibleToTheFinalCheckAndGetsNoCitation() {
        val parser = protocol()
        parser.accept(passage(1, "A claim with an invented source.").replace("\"evidence\":[]", "\"evidence\":[\"E1\",\"E404\"]"))
        assertNull(parser.failureReason)
        assertTrue(parser.checkpoint().records.single().wire.contains("E404"))
        val decoder = CombinedPassageDecoder(emptyList(), CombinedEvidenceLedger(), 10_000, strictRecords = true)
        decoder.accept(parser.checkpoint().records.single().wire + "\n", final = true)
        assertTrue("UNKNOWN_SOURCE_REFERENCE" in decoder.issues)
        assertTrue(CombinedVerdict.limits("UNKNOWN_SOURCE_REFERENCE"))
        assertFalse("UNKNOWN_SOURCE_REFERENCE" in COMBINED_FRAMING_FAILURES)
        assertFalse(CombinedVerdict.limits("UNKNOWN_CLAIM_REFERENCE"))
    }

    @Test fun optionalNullQuoteIsAcceptedButNonStringQuoteIsRejected() {
        val parser = protocol()
        parser.accept("""{"type":"decision","seq":1,"id":"D1","claim":"C1.2","disposition":"OMITTED_SCOPE","reason":"Outside scope","final_quote":null}""")
        assertEquals(1, parser.checkpoint().lastSequence)
        val invalid = protocol()
        invalid.accept("""{"type":"decision","seq":1,"id":"D1","claim":"C1.2","disposition":"OMITTED_SCOPE","reason":"Outside scope","final_quote":{}}""")
        assertEquals(0, invalid.checkpoint().lastSequence)
        assertTrue(invalid.failureReason != null)
    }

    @Test fun decisionsAndEndShareTheSameContiguousSequenceAsPassages() {
        val parser = protocol()
        parser.accept(passage(1, "A paragraph."))
        parser.accept("""{"type":"decision","seq":2,"id":"D_C1.2","claim":"C1.2","disposition":"OMITTED_SCOPE","reason":"Outside the request."}""")
        parser.accept("""{"type":"end","seq":3,"id":"END","lastSeq":2}""")
        assertTrue(parser.checkpoint().ended)
        parser.accept(passage(4, "Too late."))
        assertEquals("RECORD_AFTER_END", parser.checkpoint().failure)
        assertEquals(3, parser.checkpoint().lastSequence)
    }

    @Test fun changedStoredDigestIsRejectedBeforeResume() {
        val initial = protocol().also { it.accept(passage(1, "Original.")) }.checkpoint()
        val corrupt = initial.copy(records = initial.records.map { it.copy(digest = "corrupt") })
        assertTrue(runCatching { protocol(corrupt) }.isFailure)
    }

    @Test fun anOversizedFragmentIsPreservedWithAnExplicitLimit() {
        val parser = protocol()
        val raw = "{\"type\":\"passage\",\"text\":\"" + "x".repeat(70_000)
        parser.accept(raw)
        assertEquals("COMBINED_FRAGMENT_LIMIT", parser.checkpoint().failure)
        val restored = protocol(Json.decodeFromString(Json.encodeToString(parser.checkpoint())))
        assertEquals(raw, restored.checkpoint().pending)
    }

    @Test fun aQuotedSequenceAndUnpairedSurrogateCannotBecomeCommittedRecords() {
        for (wire in listOf(passage(1, "Text").replace("\"seq\":1", "\"seq\":\"1\""), passage(1, "Text").replace("Text", "\\uD800"))) {
            val parser = protocol()
            parser.accept(wire)
            assertTrue(parser.checkpoint().records.isEmpty())
            assertTrue(parser.checkpoint().failure != null)
        }
    }
}
