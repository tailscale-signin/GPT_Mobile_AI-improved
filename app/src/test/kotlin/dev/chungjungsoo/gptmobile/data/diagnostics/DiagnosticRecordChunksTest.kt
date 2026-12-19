package dev.chungjungsoo.gptmobile.data.diagnostics

import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticRecordChunksTest {
    @Test fun protectedPageRetainsExactLegacyOffsetsAndDigestsAtIncidentScale() {
        val wireValue = buildJsonObject {
            put("evidence", "a".repeat(4082) + "🌧" + "漢字😀".repeat(145_000))
            put("escaped", "\n\t\\" + '"')
        }
        val encoded = wireValue.toString()
        val digest = DiagnosticRecordChunks.sha256(encoded)
        val emoji = encoded.indexOf("🌧")
        assertTrue(encoded.encodeToByteArray().size > 1_230_000)
        for (offset in listOf(0, emoji - 4095, emoji, emoji + 2, encoded.length - 4097, encoded.length - 1).filter { it >= 0 }) {
            val page = requireNotNull(DiagnosticRecordChunks.redactedPage(wireValue, offset, 4096))
            var end = minOf(encoded.length, offset + 4096)
            if (end < encoded.length && encoded[end].isLowSurrogate()) end--
            assertEquals(encoded.substring(offset, end), page.content)
            assertEquals(encoded.length, page.characters)
            assertEquals(digest, page.digest)
        }
        assertEquals(null, DiagnosticRecordChunks.redactedPage(wireValue, emoji + 1, 4096))
        assertEquals(null, DiagnosticRecordChunks.redactedPage(wireValue, encoded.length, 4096))
    }

    @Test fun streamedRowsMatchTheExistingFormatAndCleanUpAfterAnInterruptedWrite() = runBlocking {
        val directory = Files.createTempDirectory("chunked-workspace-test").toFile()
        try {
            val value = buildJsonObject {
                put("payload", "a".repeat(243) + "🙂" + "escaped\n\"λ🙂".repeat(3500))
                put("safe", "[redacted]")
            }
            val expected = DiagnosticRecordChunks.encode(value.toString(), 256).map { it.toString() }.toList()
            val actual = mutableListOf<String>()
            DiagnosticRecordChunks.streamRedacted(value, directory, 2048) { actual += it }
            assertEquals(expected, actual)
            assertTrue(directory.listFiles().orEmpty().isEmpty())
            assertEquals(DiagnosticRecordChunks.sha256(value.toString()), DiagnosticRecordChunks.largePayloadDigest(value, 2048))
            assertEquals(null, DiagnosticRecordChunks.largePayloadDigest(JsonPrimitive("界".repeat(1000)), 2048))
            val failure = runCatching {
                DiagnosticRecordChunks.streamRedacted(value, directory, 2048) { throw java.io.IOException("cancelled row") }
            }.exceptionOrNull()
            assertTrue(failure is java.io.IOException)
            assertTrue(directory.listFiles().orEmpty().isEmpty())
        } finally {
            directory.deleteRecursively()
        }
        Unit
    }

    @Test fun boundedHashingPreservesUnicodePairsAtEncoderBoundaries() {
        for (value in listOf("x".repeat(2048), "x".repeat(4095) + "🎤" + "é".repeat(9000), "x".repeat(8192) + "\uD800")) {
            val expected = java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            assertEquals(DiagnosticRecordChunks.hex(expected), DiagnosticRecordChunks.sha256(value))
        }
    }

    @Test fun digestEncodingRetainsStandardSha256AndUnsignedByteValues() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", DiagnosticRecordChunks.sha256(""))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", DiagnosticRecordChunks.sha256("abc"))
        val bytes = ByteArray(256) { it.toByte() }
        val hex = DiagnosticRecordChunks.hex(bytes)
        assertEquals(512, hex.length)
        assertEquals(bytes.toList(), hex.chunked(2).map { it.toInt(16).toByte() })
    }

    @Test fun oversizedRedactedMessageReassemblesWithIndependentHashesAndUnicodeBoundaries() {
        val secret = "sk-" + "secret".repeat(300)
        val source = buildJsonObject {
            put("content", "𝕏漢字\n".repeat(32_000) + secret)
            put("run_id", "run-1")
        }
        val redacted = redactChatDebugData(source, listOf(secret)).toString()
        val chunks = DiagnosticRecordChunks.encode(redacted, 2048).toList()
        assertTrue(chunks.size > 1)
        assertTrue(redacted.toByteArray().size > 147_734)
        val reconstructed = chunks.joinToString("") { it.getValue("content").jsonPrimitive.content }
        assertEquals(redacted, reconstructed)
        assertEquals(redactChatDebugData(source, listOf(secret)), Json.parseToJsonElement(reconstructed))
        assertFalse(reconstructed.contains(secret))
        chunks.forEachIndexed { index, chunk ->
            assertEquals(JsonPrimitive(index), chunk["chunkIndex"])
            assertEquals(JsonPrimitive(chunks.size), chunk["chunkCount"])
            val value = chunk.getValue("content").jsonPrimitive.content
            assertTrue(value.length <= 2048)
            assertFalse(value.last().isHighSurrogate())
            assertEquals(DiagnosticRecordChunks.sha256(value), chunk.getValue("chunkSha256").jsonPrimitive.content)
            assertEquals(DiagnosticRecordChunks.sha256(reconstructed), chunk.getValue("recordSha256").jsonPrimitive.content)
        }
    }

    @Test fun changedChunkFailsHashVerification() {
        val chunk = DiagnosticRecordChunks.encode("secret-free text".repeat(100), 256).first()
        val changed = chunk.getValue("content").jsonPrimitive.content + "tampered"
        assertFalse(DiagnosticRecordChunks.sha256(changed) == chunk.getValue("chunkSha256").jsonPrimitive.content)
    }
}
