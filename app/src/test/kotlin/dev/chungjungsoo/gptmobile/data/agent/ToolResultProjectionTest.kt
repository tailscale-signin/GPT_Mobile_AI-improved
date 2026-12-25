package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolResultProjectionTest {
    @Test fun periodicGuidancePreservesJsonAndUsefulEvidenceWithinItsAllowance() {
        val record = ToolResultContent.Json(
            buildJsonObject {
                put("path", "src/Feature.kt")
                put("content", "fun evidence() {}\n".repeat(1000))
            }
        )
        val result = ToolResultEnvelope.withProgressCheckpoint(ToolResultEnvelope.compact(record, 2048), "\n\nPublic progress checkpoint", 2048)
        val projected = ToolResultEnvelope.element(result).jsonObject
        assertEquals(JsonPrimitive("Public progress checkpoint"), projected["progress_checkpoint"])
        assertTrue(projected.toString().toByteArray().size <= 2048)
        assertTrue(projected.toString().contains("Feature.kt"))
    }

    @Test fun progressCheckpointPreflightsLargeTextAndRetainsTheOriginalWhenItCannotFit() {
        val original = ToolResultContent.Text("source ".repeat(150_000))
        val checkpoint = "\n\nPublic progress checkpoint"
        assertTrue(ToolResultEnvelope.withProgressCheckpoint(original, checkpoint, 64) === original)
        val projected = ToolResultEnvelope.withProgressCheckpoint(original, checkpoint, 512) as ToolResultContent.Text
        assertTrue(projected.text.endsWith(checkpoint))
        assertTrue(projected.text.encodeToByteArray().size <= 512)
        assertEquals("source ".repeat(150_000), original.text)
    }

    @Test fun progressCheckpointAccountsForSurrogatesJoinedAcrossTheTextBoundary() {
        val original = ToolResultContent.Text("\uD83D")
        val checkpoint = "\uDE80"
        assertEquals(ToolResultContent.Text("🚀"), ToolResultEnvelope.withProgressCheckpoint(original, checkpoint, 4))
        assertTrue(ToolResultEnvelope.withProgressCheckpoint(original, checkpoint, 3) === original)
    }

    @Test fun progressCheckpointReplacesOnlyTheRootFieldAndUsesTheExactJsonByteCap() {
        val nested = buildJsonObject { put("progress_checkpoint", "nested 🚀") }
        val original = ToolResultContent.Json(
            buildJsonObject {
                put("progress_checkpoint", "old ".repeat(150_000))
                put("nested", nested)
            }
        )
        val expected = buildJsonObject {
            put("progress_checkpoint", "new 🚀")
            put("nested", nested)
        }
        val budget = expected.toString().encodeToByteArray().size
        val projected = ToolResultEnvelope.withProgressCheckpoint(original, "new 🚀", budget)
        assertEquals(ToolResultContent.Json(expected), projected)
        assertTrue(ToolResultEnvelope.withProgressCheckpoint(original, "new 🚀", budget - 1) === original)
    }

    @Test fun graphRevisionAndLexicalQualificationsPrecedeBulkyRows() {
        val graph = buildJsonObject {
            put("commit_sha", "a".repeat(40))
            put("coverage_complete", false)
            put("compiler_resolved", false)
            put("analysis_kind", "LEXICAL_CANDIDATES")
        }
        val original = buildJsonObject {
            put(
                "nodes",
                JsonArray(
                    (1..100).map {
                        buildJsonObject {
                            put("path", "app/File$it.kt")
                            put("confidence", "lexical")
                            put("qualified", "padding ".repeat(400))
                        }
                    }
                )
            )
            put("graph", graph)
        }
        val data = ToolResultEnvelope.element(ToolResultEnvelope.compact(ToolResultContent.Json(original), 1500)).jsonObject.getValue("data").jsonObject
        assertEquals(graph, data["graph"])
        val nodes = data.getValue("nodes") as JsonArray
        assertTrue(nodes.isNotEmpty())
        assertEquals(JsonPrimitive("lexical"), nodes.first().jsonObject["confidence"])
    }

    @Test fun longHashFieldsAreNeverTurnedIntoTruncatedStringsOrExcerptObjects() {
        val original = buildJsonObject {
            put("path", "src/Feature.kt")
            put("source_result_sha256", "a".repeat(1000))
            put("content_digest", "b".repeat(1000))
            put("nodes", JsonArray((1..80).map { JsonPrimitive("Feature$it") }))
        }
        val data = ToolResultEnvelope.element(ToolResultEnvelope.compact(ToolResultContent.Json(original), 800)).jsonObject.getValue("data").jsonObject
        for (key in listOf("source_result_sha256", "content_digest")) data[key]?.let { assertEquals(original[key], it) }
        assertEquals(original["path"], data["path"])
    }

    @Test fun oversizedSourceKeepsSignaturesAbsoluteLinesAndExactIssuedRecovery() {
        val recipe = buildJsonObject {
            put("tool", "github_read")
            put("arguments", buildJsonObject { put("view_cursor", "issued:source:offset:4096") })
        }
        val record = buildJsonObject {
            put("path", "src/Recovery.kt")
            put("start_line", 100)
            put("end_line", 303)
            put("content", "class Recovery {\n" + "    // padding with UTF8 🚀\n".repeat(200) + "    fun advance(cursor: String): String = cursor\n}")
            put("continuation_call", recipe)
            put("limitations", "boilerplate ".repeat(2000))
        }
        val projected = ToolResultEnvelope.element(ToolResultEnvelope.compact(ToolResultContent.Json(record), 1100)).jsonObject
        assertTrue(projected.toString().toByteArray().size <= 1100)
        assertEquals(JsonPrimitive(true), projected["projection_only"])
        assertEquals(JsonPrimitive(false), projected["evidence_complete"])
        val data = projected.getValue("data").jsonObject
        assertEquals(recipe, data["continuation_call"])
        assertEquals(record["path"], data["path"])
        val outline = (data.getValue("source_outline") as JsonArray).map { it.jsonObject }
        assertTrue(outline.any { it["line"] == JsonPrimitive(100) && it["signature"] == JsonPrimitive("class Recovery {") })
        assertTrue(outline.any { it["line"] == JsonPrimitive(301) && it["signature"].toString().contains("advance") })
        assertFalse(projected.toString().contains("evidenceOmitted"))
    }

    @Test fun projectionPreservesUsefulRowsInsteadOfDeletingEveryRecord() {
        val original = buildJsonObject {
            put(
                "nodes",
                JsonArray(
                    (1..40).map { index ->
                        buildJsonObject {
                            put("path", "app/Feature$index.kt")
                            put("kind", "class")
                            put("qualified", "redundant metadata ".repeat(100))
                        }
                    }
                )
            )
            put("has_more", true)
            put("next_cursor", "immutable:query:40")
        }
        val result = ToolResultEnvelope.element(ToolResultEnvelope.compact(ToolResultContent.Json(original), 1500)).jsonObject
        assertTrue(result.toString().toByteArray().size <= 1500)
        val data = result.getValue("data").jsonObject
        val nodes = data["nodes"] as JsonArray
        assertTrue(nodes.isNotEmpty())
        assertEquals(JsonPrimitive("app/Feature1.kt"), nodes.first().jsonObject["path"])
        assertEquals(original["next_cursor"], data["next_cursor"])
        assertEquals(original["has_more"], data["has_more"])
    }

    @Test fun everyUsableByteCapIsRespectedWithoutSlicingOpaqueIdentities() {
        val cursor = "opaque:" + "💡\\\"".repeat(200)
        val original = buildJsonObject {
            put("cursor", cursor)
            put("path", "src/Small.kt")
            put("content", "fun emoji() = \"🎉\"\n".repeat(500))
        }
        for (budget in listOf(0, 1, 3, 48, 96, 128, 256, 1024, 4096)) {
            val result = ToolResultEnvelope.compact(ToolResultContent.Json(original), budget)
            val text = when (result) {
                is ToolResultContent.Text -> result.text
                else -> ToolResultEnvelope.element(result).toString()
            }
            assertTrue("budget=$budget bytes=${text.toByteArray().size}", text.toByteArray().size <= budget)
            val data = (ToolResultEnvelope.element(result) as? JsonObject)?.get("data") as? JsonObject
            data?.get("cursor")?.let { assertEquals(JsonPrimitive(cursor), it) }
        }
    }

    @Test fun sourceWithoutNativeLineOriginDoesNotInventAbsoluteLines() {
        val original = buildJsonObject {
            put("path", "Snippet.kt")
            put("content", "fun detected() {}\n" + "padding\n".repeat(1000))
        }
        val result = ToolResultEnvelope.element(ToolResultEnvelope.compact(ToolResultContent.Json(original), 800)).jsonObject.getValue("data").jsonObject
        val row = (result["source_outline"] as JsonArray).first().jsonObject
        assertEquals(JsonPrimitive("fun detected() {}"), row["signature"])
        assertFalse(row.containsKey("line"))
    }

    @Test fun structuredTextProjectionAndUnicodeByteBoundaryMatchNativeJson() {
        val data = buildJsonObject {
            put("path", "src/Évidence.kt")
            put("cursor", "opaque:🚀")
            put("content", "fun exact() = \"漢字😀\"\n".repeat(500))
        }
        val raw = ToolResultContent.Text(data.toString())
        val native = ToolResultContent.Json(data)
        val exact = data.toString().toByteArray(Charsets.UTF_8).size
        assertEquals(raw, ToolResultEnvelope.compact(raw, exact))
        assertEquals(native, ToolResultEnvelope.compact(native, exact))
        for (budget in listOf(128, 256, 1024, exact - 1)) {
            val projected = ToolResultEnvelope.compact(raw, budget)
            assertEquals(ToolResultEnvelope.compact(native, budget), projected)
            val size = if (projected is ToolResultContent.Text) {
                projected.text.toByteArray(Charsets.UTF_8).size
            } else {
                ToolResultEnvelope.element(projected).toString().toByteArray(Charsets.UTF_8).size
            }
            assertTrue("budget=$budget actual=$size", size <= budget)
        }
    }

    @Test fun oversizedLinesAreSkippedWithoutLosingLaterAbsoluteLineNumbers() {
        val original = buildJsonObject {
            put("start_line", 50)
            put("content", "class First {\r\n" + "x".repeat(100_000) + "\r\nfun later() = 1\n")
        }
        val result = ToolResultEnvelope.element(ToolResultEnvelope.compact(ToolResultContent.Json(original), 1500)).jsonObject
        val data = result.getValue("data").jsonObject
        val outline = (data.getValue("source_outline") as JsonArray).map { it.jsonObject }
        assertEquals(JsonPrimitive(false), data["source_outline_scan_complete"])
        assertTrue(outline.any { it["line"] == JsonPrimitive(50) && it["signature"] == JsonPrimitive("class First {") })
        assertTrue(outline.any { it["line"] == JsonPrimitive(52) && it["signature"] == JsonPrimitive("fun later() = 1") })
        assertTrue(result.toString().toByteArray().size <= 1500)
    }

    @Test fun outlineScanStopsAtItsCharacterAllowanceAndReportsPartialCoverage() {
        val original = buildJsonObject {
            put("start_line", 1)
            put("content", "class First {\n" + "// filler\n".repeat(40_000) + "fun beyondScan() = 1")
        }
        val result = ToolResultEnvelope.element(ToolResultEnvelope.compact(ToolResultContent.Json(original), 1500)).jsonObject
        val data = result.getValue("data").jsonObject
        assertEquals(JsonPrimitive(false), data["source_outline_scan_complete"])
        assertTrue(data.getValue("source_outline").toString().contains("class First"))
        assertFalse(data.toString().contains("beyondScan"))
        assertTrue(result.toString().toByteArray().size <= 1500)
    }

    @Test fun fittingRecordIsPreservedExactly() {
        val original = ToolResultContent.Json(
            buildJsonObject {
                put("complete", true)
                put("content", "fun exact() = 1")
            }
        )
        assertEquals(original, ToolResultEnvelope.compact(original, 8192))
    }
}
