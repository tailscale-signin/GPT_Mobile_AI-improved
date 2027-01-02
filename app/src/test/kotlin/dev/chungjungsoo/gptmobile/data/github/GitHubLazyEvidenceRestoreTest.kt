package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Real book restoration/hydration; the map is only the protected persistence boundary. */
class GitHubLazyEvidenceRestoreTest {
    private val binding = "lazy-task"
    private val head = "a".repeat(40)

    @Test fun ordinarySmallReceiptsKeepTheirExactBodyWithoutReadingAnyChunk() = runBlocking {
        val fixture = Fixture(1, large = false)
        val before = fixture.saved.toMap()
        val restored = fixture.book()
        restored.restore()
        val row = restored.snapshot().first.values.single()
        assertEquals(fixture.payload, row["result"])
        assertEquals(null, row["review_projection"])
        assertTrue(restored.complete())
        assertTrue(fixture.reads.none { it.startsWith("original_") })
        assertEquals(before, fixture.saved)
    }

    @Test fun processRestoreKeepsSixBoundedEnvelopesAndHydratesOnlyTheRequestedExactOriginal() = runBlocking {
        val fixture = Fixture(6)
        val before = fixture.saved.toMap()
        val restored = fixture.book()
        restored.restore()
        assertTrue(restored.complete())
        val (projected, epoch) = restored.snapshot()
        assertEquals(6, projected.size)
        assertTrue(projected.values.sumOf { it.toString().length } < 64 * 1024)
        assertTrue(projected.values.all { it["verification_eligible"] == JsonPrimitive(true) && it["review_projection_complete"] == JsonPrimitive(false) })
        assertEquals(before, fixture.saved)
        val id = fixture.ids.first()
        // Re-observing a completed checkpoint result keeps the same immutable receipt.
        // It must not eagerly rehydrate a second full tree after the process restore.
        restored.observe(
            ProviderEvent.ToolCall("call-1", "github_context", buildJsonObject { put("action", "repo_status") }),
            AgentToolResult("call-1", ToolResultContent.Json(JsonObject(emptyMap())), false)
        )
        assertEquals(projected, restored.snapshot().first)
        assertEquals(before, fixture.saved)
        val reobservedProcess = fixture.book()
        reobservedProcess.observe(
            ProviderEvent.ToolCall("call-1", "github_context", buildJsonObject { put("action", "repo_status") }),
            AgentToolResult("call-1", ToolResultContent.Json(JsonObject(emptyMap())), false)
        )
        assertEquals(projected.getValue(id), reobservedProcess.snapshot().first.getValue(id))
        assertTrue(reobservedProcess.complete())
        assertEquals(before, fixture.saved)
        val report = buildJsonObject {
            put("schema", "github.verification.v1")
            put("binding", binding)
            put("request_digest", fixture.requestDigest)
            put(
                "requirements",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("id", "requested-source")
                            put("missing_evidence_ids", JsonArray(listOf(JsonPrimitive(id))))
                        }
                    )
                )
            )
        }
        fixture.saved[fixture.verdictKey] = report
        set(restored, "taskContract", fixture.contract)
        fixture.reads.clear()
        assertEquals(1, restored.recoverMissingProof(report))
        val exact = restored.snapshot().first.getValue(id)
        assertNotNull((exact["result"] as JsonObject)["body"])
        assertEquals(fixture.sourceDigest, exact["result_sha256"])
        assertEquals(epoch, restored.snapshot().second)
        assertTrue(restored.complete())
        assertTrue(restored.retentionStatus()["evidence_retention_complete"] == JsonPrimitive(true))
        assertTrue("Only selected proof is decoded", fixture.reads.filter { it.startsWith("original_") }.all { it.startsWith("original_${id}_") })
        assertEquals(before, fixture.saved.filterKeys { it != fixture.verdictKey })
        assertEquals(0, restored.recoverMissingProof(report))
        val nextProcess = fixture.book()
        nextProcess.restore()
        assertTrue(nextProcess.snapshot().first.values.sumOf { it.toString().length } < 64 * 1024)
        assertTrue(nextProcess.complete())
    }

    @Test fun missingCorruptForeignOrChangedProtectedOriginalsRemainIneligibleAndIncomplete() = runBlocking {
        for (variant in listOf("MISSING", "CORRUPT", "FOREIGN_CHUNK", "WRONG_HEADER", "CHANGED_MANIFEST", "FORGED_NULL_FACT")) {
            val fixture = Fixture(1)
            val id = fixture.ids.single()
            val chunkId = fixture.saved.keys.first { it.startsWith("original_") }
            when (variant) {
                "MISSING" -> fixture.saved.remove(chunkId)
                "CORRUPT" -> fixture.saved[chunkId] = JsonObject(fixture.saved.getValue(chunkId) + ("text" to JsonPrimitive("damaged")))
                "FOREIGN_CHUNK" -> fixture.saved[chunkId] = JsonObject(fixture.saved.getValue(chunkId) + ("binding" to JsonPrimitive("foreign-task")))
                "WRONG_HEADER" -> fixture.saved[id] = JsonObject(fixture.saved.getValue(id) + ("arguments" to buildJsonObject { put("action", "other") }))
                "CHANGED_MANIFEST" -> fixture.changeManifestOnLastChunk = true
                "FORGED_NULL_FACT" -> {
                    val manifest = fixture.saved.getValue(id)
                    fixture.saved[id] = JsonObject(manifest + ("result" to JsonObject((manifest.getValue("result") as JsonObject) + ("head_sha" to JsonNull))))
                }
            }
            val restored = fixture.book()
            restored.restore()
            assertFalse(variant, restored.complete())
            val row = restored.snapshot().first.getValue(id)
            assertEquals(variant, JsonPrimitive(false), row["verification_eligible"])
            assertEquals(variant, JsonPrimitive("ORIGINAL_RECEIPT_UNAVAILABLE"), row["exclusion_reason"])
            assertEquals(variant, JsonPrimitive(false), restored.retentionStatus()["evidence_retention_complete"])
        }
    }

    @Test fun revokedCatalogKeepsCapturedPartialMaterialWithoutGrantingProofOrRewritingOriginals() = runBlocking {
        val fixture = Fixture(1)
        val before = fixture.saved.toMap()
        val restored = fixture.book(emptySet())
        restored.restore()
        val row = restored.snapshot().first.values.single()
        assertTrue(restored.complete()) // The source is retained; current authority is a separate decision.
        assertEquals(JsonPrimitive(false), row["verification_eligible"])
        assertEquals(JsonPrimitive("TOOL_NOT_AUTHORIZED_IN_CURRENT_CATALOG"), row["exclusion_reason"])
        assertEquals(JsonPrimitive(head), (row["result"] as JsonObject)["head_sha"])
        assertEquals(before, fixture.saved)
    }

    @Test fun realProjectorNullShapesRetainOnlyArrayAndWholeResultOmissionSemantics() = runBlocking {
        val omitted = JsonPrimitive("omitted source ".repeat(12_000))
        fun receipt(result: JsonElement): JsonObject = buildJsonObject {
            put("schema", "github.evidence.v1")
            put("binding", binding)
            put("receipt_id", "ev_" + "b".repeat(24))
            put("call_id", "null-shapes")
            put("tool", "github_context")
            put("repository", "owner/repo")
            put("trusted", true)
            put("success", true)
            put("arguments", buildJsonObject { put("action", "repo_status") })
            put("result", result)
            put("result_sha256", GitHubEvidenceBook.digest(result.toString()))
        }
        suspend fun valid(original: JsonObject, projection: JsonObject): Boolean {
            val text = original.toString()
            val chunks = text.chunked(128 * 1024)
            return GitHubOriginalReceiptReader.validate(projection, GitHubEvidenceBook.digest(text), text.length.toLong(), 8 * 1024 * 1024, chunks.size) { chunks[it] }
        }
        val objectSource = receipt(
            buildJsonObject {
                put("conclusion", "success")
                put("body", omitted)
                put("items", JsonArray(listOf(omitted, JsonPrimitive(7))))
            }
        )
        val projection = GitHubEvidenceProjection.receipt(objectSource)
        val projectedResult = projection.getValue("result") as JsonObject
        assertEquals(JsonNull, (projectedResult["items"] as JsonArray)[0])
        assertTrue(valid(objectSource, projection))
        assertFalse(valid(objectSource, JsonObject(projection + ("result" to JsonObject(projectedResult + ("conclusion" to JsonNull))))))
        val actualNull = receipt(
            buildJsonObject {
                put("conclusion", JsonNull)
                put("body", omitted)
            }
        )
        assertTrue(valid(actualNull, GitHubEvidenceProjection.receipt(actualNull)))
        val scalarSource = receipt(omitted)
        val scalarProjection = GitHubEvidenceProjection.receipt(scalarSource)
        assertEquals(JsonNull, scalarProjection["result"])
        assertEquals(JsonPrimitive(false), scalarProjection["review_projection_complete"])
        assertTrue(valid(scalarSource, scalarProjection))
        assertFalse(valid(scalarSource, JsonObject(scalarProjection + ("review_projection_complete" to JsonPrimitive(true)))))
    }

    private fun set(book: GitHubEvidenceBook, field: String, value: Any) = GitHubEvidenceBook::class.java.getDeclaredField(field).apply { isAccessible = true }.set(book, value)

    private inner class Fixture(count: Int, large: Boolean = true) {
        val saved = linkedMapOf<String, JsonObject>()
        val ids = (1..count).map { "ev_" + GitHubEvidenceBook.digest("$binding|call-$it").take(24) }
        val reads = mutableListOf<String>()
        val requestDigest = GitHubEvidenceBook.digest("inspect selected original")
        val verdictKey = "verification_current_" + GitHubEvidenceBook.digest(binding).take(24)
        val contract = buildJsonObject {
            put("schema", "github.task-contract.v1")
            put("binding", binding)
            put("repository", "owner/repo")
            put("request_digest", requestDigest)
            put("accepted_head_sha", head)
        }
        val payload = buildJsonObject {
            put("head_sha", head)
            put("body", if (large) "log ".repeat(400_000) else "small original")
        }
        val sourceDigest = JsonPrimitive(GitHubEvidenceBook.digest(payload.toString()))
        var changeManifestOnLastChunk = false
        private val lastChunks = mutableSetOf<String>()

        init {
            for ((index, id) in ids.withIndex()) {
                val original = buildJsonObject {
                    put("schema", "github.evidence.v1")
                    put("receipt_id", id)
                    put("binding", binding)
                    put("repository", "owner/repo")
                    put("call_id", "call-${index + 1}")
                    put("tool", "github_context")
                    put("trusted", true)
                    put("success", true)
                    put("source_head_sha", head)
                    put("head_observation", true)
                    put("epoch", 0)
                    put("observed_at_ms", 1000)
                    put("arguments", buildJsonObject { put("action", "repo_status") })
                    put("result", payload)
                    put("result_sha256", sourceDigest)
                }
                if (!large) {
                    saved[id] = original
                    continue
                }
                val text = original.toString()
                val hash = GitHubEvidenceBook.digest(text)
                val refs = text.chunked(128 * 1024).mapIndexed { part, body ->
                    val chunkId = "original_${id}_${hash.take(24)}_$part"
                    val digest = GitHubEvidenceBook.digest(body)
                    saved[chunkId] = buildJsonObject {
                        put("schema", "github.evidence-chunk.v1")
                        put("binding", binding)
                        put("receipt_id", id)
                        put("index", part)
                        put("offset_utf16", part * 128 * 1024)
                        put("sha256", digest)
                        put("text", body)
                    }
                    buildJsonObject {
                        put("id", chunkId)
                        put("offset_utf16", part * 128 * 1024)
                        put("characters", body.length)
                        put("sha256", digest)
                    }
                }
                saved[id] = JsonObject(
                    GitHubEvidenceProjection.receipt(original) + buildJsonObject {
                        put("original_chunks", JsonArray(refs))
                        put("original_receipt_sha256", hash)
                        put("original_receipt_characters", text.length)
                    }
                )
                lastChunks += (refs.last().getValue("id") as JsonPrimitive).content
            }
        }

        fun book(trusted: Set<String> = setOf("github_context")) = GitHubEvidenceBook(binding, "owner/repo", "main", trusted, now = { 1000 }, load = { key ->
            reads += key
            val value = saved[key]
            if (changeManifestOnLastChunk && key in lastChunks) {
                val id = ids.single()
                saved[id] = JsonObject(saved.getValue(id) + ("changed_generation" to JsonPrimitive(true)))
            }
            value
        }, retainedIds = { ids }, latestVerdict = { saved[verdictKey] })
    }
}
