package dev.chungjungsoo.gptmobile.studio.mesh

import java.io.IOException
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NexusLinkClientTest {
    @get:Rule val temp = TemporaryFolder()
    private val model = ByteArray(LINK_CHUNK * 2 + 7) { (it % 253).toByte() }
    private val job = linkFixture().copy(
        bytes = model.size,
        sha256 = MessageDigest.getInstance("SHA-256").digest(model).joinToString("") { "%02x".format(it) }
    )

    @Test
    fun resumeAtServerCursorSubmitsOnlyAfterLastConfirmedChunk() = runBlocking {
        val source = temp.newFile().also { it.writeBytes(model) }
        var offset = 29
        val phases = mutableListOf<String>()
        val status = job.receive(job.response("uploading", offset))
        val result = uploadLink(source, status, { path, body ->
            requireNotNull(body)
            if (path.endsWith("/submit")) {
                assertEquals(model.size, offset)
                assertTrue(body.isEmpty())
                job.response("pending")
            } else {
                assertEquals("${job.path}/chunk", path)
                assertEquals(offset.toString(), body.str("offset"))
                val decoded = Base64.getDecoder().decode(body.str("data"))
                assertTrue(decoded.size in 1..LINK_CHUNK)
                assertArrayEquals(model.copyOfRange(offset, offset + decoded.size), decoded)
                offset += decoded.size
                job.response("uploading", offset)
            }
        }) { phases.add(requireNotNull(it.receipt).state) }
        assertEquals(listOf("uploading", "uploading", "pending"), phases)
        assertTrue(requireNotNull(result.receipt).waiting)
    }

    @Test
    fun wrongOffsetCancellationAndChangedBytesNeverSubmit() {
        val source = temp.newFile().also { it.writeBytes(model) }
        val start = job.receive(job.response("uploading", 0))
        var calls = 0
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                uploadLink(source, start, { _, _ ->
                    calls++
                    job.response("uploading", 10)
                }, {})
            }
        }
        assertEquals(1, calls)
        assertThrows(CancellationException::class.java) {
            runBlocking {
                uploadLink(source, start, { _, _ ->
                    calls++
                    throw CancellationException()
                }, {})
            }
        }
        assertEquals(2, calls)
        source.writeBytes(model.apply { this[0] = 45 })
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                uploadLink(source, start, { _, _ ->
                    calls++
                    error("No network expected")
                }, {})
            }
        }
        assertEquals(2, calls)
    }

    @Test
    fun aLostSubmitIsNeverRepeatedWhenTheServerReportsPendingOrUncertain() {
        val file = temp.newFile().also { it.writeBytes(model) }
        var submits = 0
        assertThrows(IOException::class.java) {
            runBlocking {
                uploadLink(file, job.receive(job.response("uploading")), { path, _ ->
                    assertEquals("${job.path}/submit", path)
                    submits++
                    throw IOException("Lost response")
                }, {})
            }
        }
        runBlocking {
            for (state in listOf("pending", "importing", "review", "saved", "declined", "cancelled", "failed", "unknown", "undone")) {
                val known = job.receive(job.response(state))
                assertEquals(known, uploadLink(file, known, { _, _ -> error("Blind retry") }, {}))
            }
        }
        assertEquals(1, submits)
    }

    @Test
    fun returnedFramesAreRelatedOnceAndCannotReviveDeletedOrPrivateAssets() = runBlocking {
        val library = MeshLibrary(temp.newFolder())
        library.load()
        val source = MeshRecord(title = "Scout", phase = "done", file = "model.glb", roomId = 7, roomCreated = 22)
        library.insert(source)
        library.artifact(source).writeBytes(model)
        val transfer = job.copy(sourceId = source.id)
        val id = frameId(transfer, "after")
        assertNotEquals(id, frameId(transfer, "before"))
        val child = MeshRecord(id = id, parent = source.id, roomId = 7, roomCreated = 22, title = "Unreal", operation = "render", phase = "done", file = "model.png")
        val data = byteArrayOf(1, 2, 3)
        assertTrue(runCatching { library.attachLinkFrame(source, child.copy(roomId = 8), data) }.isFailure)
        library.attachLinkFrame(source, child, data)
        library.attachLinkFrame(source, child, data)
        assertEquals(1, library.records.value.count { it.parent == source.id })
        assertArrayEquals(data, library.artifact(child).readBytes())
        library.remove(source.id)
        assertTrue(runCatching { library.attachLinkFrame(source, child, data) }.isFailure)
        assertFalse(library.directory(source.id).exists())
        val ephemeral = MeshLibrary(temp.newFolder(), ephemeral = true)
        ephemeral.load()
        ephemeral.insert(source)
        assertTrue(runCatching { ephemeral.attachLinkFrame(source, child, data) }.isFailure)
    }
}
