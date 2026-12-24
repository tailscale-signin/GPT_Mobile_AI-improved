package dev.chungjungsoo.gptmobile.data.workspace

import java.io.ByteArrayOutputStream
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtectedCheckpointBodiesTest {
    @Test fun immutableChecklistBodyIsSharedAcrossCurrentAndAnswerWrappersWithoutChangingJson() {
        val body = buildJsonObject {
            put("schema", "checklist")
            put("evidence", "source-".repeat(20_000))
        }
        val current = buildJsonObject {
            put("phase", "VERIFIED")
            put("test_checklist", body)
            put("response_delivered", false)
        }
        val answer = buildJsonObject {
            put("text", "Prepared report")
            put("verdict", current)
            put("delivery", "PENDING")
        }
        fun parts(value: JsonObject) = ProtectedCheckpointBodies.split(value, value.toString().encodeToByteArray()).also { chunks ->
            val output = ByteArrayOutputStream()
            chunks.forEach(output::write)
            assertArrayEquals(value.toString().encodeToByteArray(), output.toByteArray())
            assertTrue(chunks.size <= 25)
            assertTrue(chunks.all { it.size <= 60_000 })
        }
        val a = parts(current).map { ProtectedCheckpointBodies.hash(it) }.toSet()
        val b = parts(answer).map { ProtectedCheckpointBodies.hash(it) }.toSet()
        assertTrue("Large immutable body chunks survive wrapper changes", a.intersect(b).size >= 2)
    }

    @Test fun contentIdentityCannotCrossChatOrAcceptedTaskAndLegacyBytesRemainReadable() {
        val body = "same source".encodeToByteArray()
        val a = ProtectedCheckpointBodies.reference(4, "github-evidence:task-a:verification_current", body, 0)
        assertEquals(a, ProtectedCheckpointBodies.reference(4, "github-evidence:task-a:answer_current", body, 0))
        assertNotEquals(a, ProtectedCheckpointBodies.reference(5, "github-evidence:task-a:answer_current", body, 0))
        assertNotEquals(a, ProtectedCheckpointBodies.reference(4, "github-evidence:task-b:answer_current", body, 0))
        assertNotEquals(a, ProtectedCheckpointBodies.reference(4, "github-evidence:task-a:answer_current", body, 1))
        assertTrue(a.matches(Regex("workspace-memory-4-[A-Za-z0-9_-]{1,90}")))
    }

    @Test fun semanticBoundaryOverheadDoesNotIncreaseTheExistingRetentionCeiling() {
        val value = buildJsonObject { repeat(12) { index -> put(if (index == 0) "test_checklist" else "field_$index", "x".repeat(120_000)) } }
        val original = value.toString().encodeToByteArray()
        val chunks = ProtectedCheckpointBodies.split(value, original)
        assertTrue(chunks.size <= 25)
        assertEquals(original.size, chunks.sumOf { it.size })
        assertThrows(IllegalArgumentException::class.java) { ProtectedCheckpointBodies.split(value, ByteArray(1_500_001)) }
    }

    @Test fun readReuseIsBoundedAndCannotReturnAnotherRevision() {
        val cache = ProtectedCheckpointReadCache()
        val source = buildJsonObject { put("version", 1) }
        cache.retain("same-row-revision-a", source, 1_000_000)
        assertSame(source, cache.get("same-row-revision-a"))
        assertNull(cache.get("same-row-revision-b"))
        cache.retain("other-row", JsonObject(mapOf("version" to JsonPrimitive(2))), 1_000_000)
        assertSame(source, cache.get("same-row-revision-a"))
        cache.retain("third-row", JsonObject(mapOf("version" to JsonPrimitive(3))), 1_000_001)
        assertNull(cache.get("same-row-revision-a"))
        cache.clear()
        assertNull(cache.get("other-row"))
    }

    @Test fun hydrationBufferWipesReplacedAndClearedStorageAndPreservesExactBytes() {
        val buffer = ProtectedCheckpointBuffer(ProtectedCheckpointBodies.MAXIMUM_BYTES)
        val field = buffer.javaClass.getDeclaredField("bytes").apply { isAccessible = true }
        val original = ("{\"x\":\"" + "π✓".repeat(5000) + "\"}").encodeToByteArray()
        assertTrue(buffer.append(original.copyOfRange(0, 7)))
        val replaced = field.get(buffer) as ByteArray
        assertTrue(buffer.append(original.copyOfRange(7, original.size)))
        assertTrue(replaced.all { it == 0.toByte() })
        assertEquals(original.size, buffer.size)
        assertEquals(original.decodeToString(), buffer.decode())
        assertEquals(ProtectedCheckpointBodies.hash(original), buffer.digest())
        assertTrue(!buffer.append(ByteArray(ProtectedCheckpointBodies.MAXIMUM_BYTES)))
        assertEquals(original.size, buffer.size)
        val retained = field.get(buffer) as ByteArray
        buffer.clear()
        assertTrue(retained.all { it == 0.toByte() })
        assertEquals(0, buffer.size)
        assertTrue(buffer.append(byteArrayOf(0xc3.toByte(), 0x28)))
        assertTrue(runCatching { buffer.decode() }.isFailure)
        buffer.clear()
        assertTrue(buffer.append(ByteArray(ProtectedCheckpointBodies.MAXIMUM_BYTES)))
        assertTrue(!buffer.append(byteArrayOf(1)))
        assertEquals(ProtectedCheckpointBodies.MAXIMUM_BYTES, buffer.size)
        buffer.clear()
    }
}
