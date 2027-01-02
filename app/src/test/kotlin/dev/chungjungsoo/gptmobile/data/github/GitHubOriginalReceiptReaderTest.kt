package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.ReplayUtf8
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubOriginalReceiptReaderTest {
    @Test fun sixLargeOriginalsValidateTheirBoundedProjectionWithoutReconstructingTheResultTree() = runBlocking {
        for (id in 1..6) {
            val source = original(id)
            val text = source.toString()
            val parts = chunks(text)
            val reads = mutableListOf<Int>()
            val manifest = projection(source)
            assertTrue(
                GitHubOriginalReceiptReader.validate(manifest, ReplayUtf8.observe(text).sha256, text.length.toLong(), 8 * 1024 * 1024, parts.size) { index ->
                    reads += index
                    parts[index]
                }
            )
            assertEquals(parts.indices.toList(), reads)
            assertTrue("The retained envelope is independent of the giant omitted scalar", manifest.toString().length < 1024)
            assertFalse((manifest.getValue("result") as JsonObject).containsKey("body"))
        }
    }

    @Test fun strictJsonIdentityAndProjectedValuesCannotBeChangedOrDuplicated() = runBlocking {
        val source = original(1, "small")
        val manifest = projection(source)
        val text = source.toString()
        val malformed = listOf(
            "[]", "null", "\"source\"", "$text {}",
            text.replace("\"binding\":\"task\"", "\"binding\":\"task\",\"binding\":\"task\""),
            text.replace("\"binding\":\"task\"", "\"binding\":\"other-task\""),
            text.replace("\"body\":\"small\"", "\"body\":\"bad\\q\""),
            text.replace("\"body\":\"small\"", "\"body\":[1,]"),
            text.replace("\"head_sha\":\"${"a".repeat(40)}\"", "\"head_sha\":\"${"b".repeat(40)}\"")
        )
        for (invalid in malformed) assertFalse(invalid.take(100), validate(manifest, invalid))
        assertFalse(validate(JsonObject(manifest + ("repository" to JsonPrimitive("foreign/repo"))), text))
        assertFalse(validate(JsonObject(manifest + ("result" to buildJsonObject { put("head_sha", "b".repeat(40)) })), text))
        assertTrue(validate(manifest, text))
    }

    @Test fun missingCorruptOrChangedChunksAndWrongWholeDigestNeverCertifyAProjection() = runBlocking {
        val source = original(1)
        val text = source.toString()
        val parts = chunks(text)
        val manifest = projection(source)
        val expected = ReplayUtf8.observe(text).sha256
        for (failure in listOf("MISSING", "CORRUPT", "CHANGED")) {
            assertFalse(
                GitHubOriginalReceiptReader.validate(manifest, expected, text.length.toLong(), 8 * 1024 * 1024, parts.size) { index ->
                    when {
                        index == parts.lastIndex && failure == "MISSING" -> null
                        index == 1 && failure == "CORRUPT" -> "!" + parts[index].drop(1)
                        index == parts.lastIndex && failure == "CHANGED" -> parts[index].replace("tail", "edit")
                        else -> parts[index]
                    }
                }
            )
        }
        assertFalse(GitHubOriginalReceiptReader.validate(manifest, "0".repeat(64), text.length.toLong(), 8 * 1024 * 1024, parts.size) { parts[it] })
        assertFalse(GitHubOriginalReceiptReader.validate(manifest, expected, text.length.toLong() + 1, 8 * 1024 * 1024, parts.size) { parts[it] })
    }

    @Test fun cancellationClosesTheReaderAndAllowsASeparateRestoreAttempt() = runBlocking {
        val source = original(1)
        val text = source.toString()
        val parts = chunks(text)
        val manifest = projection(source)
        assertNull(
            withTimeoutOrNull(100) {
                GitHubOriginalReceiptReader.validate(manifest, ReplayUtf8.observe(text).sha256, text.length.toLong(), 8 * 1024 * 1024, parts.size) { index ->
                    if (index == 1) awaitCancellation()
                    parts[index]
                }
            }
        )
        assertTrue(validate(manifest, text))
    }

    @Test fun aProjectionCannotClaimCompleteResultCoverageOrDifferentArgumentIdentity() = runBlocking {
        val source = original(1, "source body")
        val text = source.toString()
        assertFalse(validate(JsonObject(projection(source) + ("review_projection_complete" to JsonPrimitive(true))), text))
        val badArguments = JsonObject(
            projection(source) + (
                "arguments" to buildJsonObject {
                    put("action", "logs")
                    put("job_id", 2)
                }
                )
        )
        assertFalse(validate(badArguments, text))
    }

    @Test fun selectedHydrationReturnsTheExactOriginalAndStillRequiresItsDigestAndHeader() = runBlocking {
        val source = original(1)
        val text = source.toString()
        val parts = chunks(text)
        val manifest = projection(source)
        val digest = ReplayUtf8.observe(text).sha256
        val hydrated = GitHubOriginalReceiptReader.hydrate(manifest, digest, text.length.toLong(), 8 * 1024 * 1024, parts.size) { parts[it] }
        assertEquals(source, hydrated)
        assertSame(manifest["arguments"], hydrated?.get("arguments"))
        assertNull(GitHubOriginalReceiptReader.hydrate(manifest, "0".repeat(64), text.length.toLong(), 8 * 1024 * 1024, parts.size) { parts[it] })
        assertNull(GitHubOriginalReceiptReader.hydrate(JsonObject(manifest + ("binding" to JsonPrimitive("foreign"))), digest, text.length.toLong(), 8 * 1024 * 1024, parts.size) { parts[it] })
    }

    private suspend fun validate(manifest: JsonObject, text: String): Boolean {
        val chunks = chunks(text)
        return GitHubOriginalReceiptReader.validate(manifest, ReplayUtf8.observe(text).sha256, text.length.toLong(), 8 * 1024 * 1024, chunks.size) { chunks[it] }
    }

    private fun original(id: Int, body: String = "record \"\\\n漢🚀 ".repeat(120_000)): JsonObject = buildJsonObject {
        put("schema", "github.evidence.v1")
        put("receipt_id", "receipt-$id")
        put("binding", "task")
        put("call_id", "call-$id")
        put("tool", "github_ci")
        put("repository", "owner/repo")
        put(
            "arguments",
            buildJsonObject {
                put("action", "logs")
                put("job_id", id)
            }
        )
        put("trusted", true)
        put(
            "result",
            buildJsonObject {
                put("head_sha", "a".repeat(40))
                put("body", body)
                put("ending", "tail")
            }
        )
        put("result_sha256", "b".repeat(64))
    }

    private fun projection(source: JsonObject): JsonObject = JsonObject(
        source + buildJsonObject {
            put(
                "result",
                buildJsonObject {
                    put("head_sha", "a".repeat(40))
                    put("ending", "tail")
                }
            )
            put("review_projection", "EXACT_VALUES_WITH_DURABLE_ORIGINAL")
            put("review_projection_complete", false)
        }
    )

    private fun chunks(text: String): List<String> = buildList {
        var from = 0
        while (from < text.length) {
            var end = minOf(from + 128 * 1024, text.length)
            if (end < text.length && text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) end--
            add(text.substring(from, end))
            from = end
        }
    }
}
