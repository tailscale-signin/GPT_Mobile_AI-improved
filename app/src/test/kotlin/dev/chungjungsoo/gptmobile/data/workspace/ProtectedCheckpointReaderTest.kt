package dev.chungjungsoo.gptmobile.data.workspace

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A saved projection stays available to its writer without weakening any later read. */
class ProtectedCheckpointReaderTest {
    private val stored = mutableMapOf<String, ByteArray>()
    private val generations = mutableMapOf<String, String>()
    private var decryptions = 0
    private val cache = ProtectedCheckpointReadCache()
    private val reader = ProtectedCheckpointReader(
        cache,
        read = { name -> stored[name]?.copyOf().also { decryptions++ } },
        revision = { generations[it] }
    )

    private fun value(text: String) = buildJsonObject { put("text", text) }
    private fun save(name: String, value: JsonObject, generation: Char): JsonObject {
        val bytes = value.toString().encodeToByteArray()
        stored[name] = bytes
        generations[name] = generation.toString().repeat(64)
        return buildJsonObject {
            put("protectedBodyChunks", JsonArray(listOf(JsonPrimitive(name))))
            put("digest", ProtectedCheckpointBodies.hash(bytes))
            put("bodyFormat", "CONTENT_ADDRESSED_SCOPED_V1")
        }
    }

    @Test fun theWriterReadsItsOwnRecordBackWithoutDecryptingIt() = runTest {
        val metadata = save("workspace-memory-4-a", value("one"), 'a')
        reader.retainWritten(4, "record", metadata, value("one"), 32)
        assertEquals(value("one"), reader.read(4, "record", metadata) { true })
        assertEquals(0, decryptions)
    }

    @Test fun revokedAccessOrANewCiphertextNeverUsesTheRetainedCopy() = runTest {
        val metadata = save("workspace-memory-4-a", value("one"), 'a')
        reader.retainWritten(4, "record", metadata, value("one"), 32)
        assertNull(reader.read(4, "record", metadata) { false })
        reader.retainWritten(4, "record", metadata, value("one"), 32)
        generations["workspace-memory-4-a"] = "b".repeat(64)
        assertEquals(value("one"), reader.read(4, "record", metadata) { true })
        assertEquals(1, decryptions)
        // Another chat, another record and changed metadata each keep their own identity.
        assertNull(reader.read(5, "record", metadata) { true })
        assertEquals(value("one"), reader.read(4, "other", metadata) { true })
        assertEquals(2, decryptions)
    }

    @Test fun aRecordWithoutAKnownCiphertextIsNotRetained() = runTest {
        val metadata = save("workspace-memory-4-a", value("one"), 'a')
        generations.clear()
        reader.retainWritten(4, "record", metadata, value("changed"), 32)
        assertEquals(value("one"), reader.read(4, "record", metadata) { true })
        assertEquals(1, decryptions)
    }

    @Test fun theTwoAlternatingSuiteProjectionsFitTogether() {
        val large = value("x")
        cache.retain("checklist", large, 1_070_000)
        cache.retain("verification", large, 1_270_000)
        assertEquals(large, cache.get("checklist"))
        assertEquals(large, cache.get("verification"))
        cache.retain("answer", large, 1_300_000)
        assertNull(cache.get("checklist"))
    }
}
