package dev.chungjungsoo.gptmobile.studio.mesh

import java.io.File
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MeshProtocolTest {
    private fun doc(value: String) = Json.parseToJsonElement(value).jsonObject

    private val global = discoverMesh(
        doc(
            """{"data":[{"id":"tencent/hy-3d-3.6","pricing":{"request":"1.4","image_request":"1.3"},
               "supported_parameters":{"output_format":{"values":["glb"]},"enable_pbr":{},"images":{},
               "face_count":{"min":3000,"max":1500000}}}]}"""
        ),
        "global",
        "pinned",
        "OpenRouter",
        true
    )
    private val local = MeshEngine("pc", "pairing", "Gateway", false, meshOps.keys.toList())
    private val row = MeshRecord(title = "A brass compass", engine = global, operation = "generate")

    @Test
    fun hintsAndCommandsDoNotStealQuestionsOrImageRequests() {
        assertTrue(meshHint("What's a GLB?"))
        assertFalse(meshCommand("What's a GLB?"))
        assertFalse(meshCommand("Create a photo of a 3D printed vase"))
        assertFalse(meshCommand("Make a 3D mesh?"))
        assertFalse(meshCommand("Build a model for forecasting"))
        assertTrue(meshCommand("/3D a guitar"))
        assertTrue(meshCommand("Please create a low-poly lantern"))
        assertTrue(meshCommand("Make a 3D model of this image"))
    }

    @Test
    fun globalTextAndViewsUseSeparateBillingAndMutuallyExclusiveFields() {
        assertEquals("1.4", global.price(0))
        assertEquals("1.3", global.price(4))
        assertEquals(200000, global.maxFaces)
        val policy = doc("""{"allow_fallbacks":false}""")
        val text = row.payload(emptyList(), policy)
        assertEquals(policy, text.obj("provider"))
        assertEquals("glb", text.str("output_format"))
        assertEquals("true", text.str("enable_pbr"))
        assertEquals(row.title, text.str("prompt"))
        assertFalse("image_url" in text)
        val photo = row.copy(refs = 4).payload(listOf("F", "B", "L", "R"))
        assertFalse("prompt" in photo)
        assertEquals("data:image/png;base64,F", photo.str("image_url"))
        assertEquals(listOf("back_view", "left_view", "right_view"), photo.arr("images").map { it.jsonObject.str("role") })
        assertEquals("data:image/png;base64,R", photo.arr("images").last().jsonObject.str("url"))
    }

    @Test
    fun rejectInvalidSubmissionsBeforeTransport() {
        listOf(
            row.copy(title = " "),
            row.copy(title = "x".repeat(1025)),
            row.copy(options = MeshOptions(faces = 2999)),
            row.copy(engine = global.copy(textPrice = "")),
            row.copy(engine = global.copy(multi = false), refs = 2),
            row.copy(engine = local, refs = 2),
            row.copy(engine = global, operation = "render")
        ).forEach { invalid ->
            assertThrows(IllegalArgumentException::class.java) { invalid.payload(List(invalid.refs) { "photo" }) }
        }
    }

    @Test
    fun localCapabilitiesNeverFallThroughToCloud() {
        val pc = discoverMesh(doc("""{"operations":["render","unknown"],"max_input_bytes":5000}"""), "pc", "device", "PC", false)
        assertEquals(listOf("render"), pc.operations)
        assertEquals(5000, pc.limit)
        assertThrows(IllegalArgumentException::class.java) { row.copy(engine = pc, refs = 1).payload(listOf("png")) }
        assertThrows(IllegalArgumentException::class.java) { safeRemote("../id", true) }
        assertThrows(IllegalArgumentException::class.java) { safeRemote("3d-../x", true) }
        assertThrows(IllegalArgumentException::class.java) { safeRemote("3d-123", false) }
    }

    @Test
    fun everyLocalOperationHasAnArtifactAndOnlySendsItsOwnOptions() {
        assertEquals(meshOps.keys, meshExtensions.keys)
        val opts = MeshOptions(texture = 2048, device = "gpu", frames = 8, samples = 4)
        meshOps.keys.filterNot { it == "smoke" }.forEach { operation ->
            val request = row.copy(engine = local, operation = operation, refs = 1, options = opts).payload(listOf("bytes"))
            assertEquals(row.id, request.str("id"))
            assertEquals(operation, request.str("operation"))
            assertEquals("bytes", request.str("input"))
            assertFalse("prompt" in request)
            val options = request.obj("options")
            when (operation) {
                "generate" -> assertEquals("2048", request.str("texture_size"))
                "turntable" -> assertEquals(doc("""{"size":1024,"device":"gpu","frames":8,"samples":4}"""), options)
                "render" -> assertEquals(doc("""{"size":2048,"device":"gpu","samples":4}"""), options)
                "lod", "remesh" -> assertEquals(doc("""{"targetTriangles":20000}"""), options)
                "bake" -> assertEquals(doc("""{"size":2048}"""), options)
                else -> assertTrue(options.isEmpty())
            }
        }
    }

    @Test
    fun gpuQualificationNeverSendsTheUserInput() {
        val caps = discoverMesh(doc("""{"operations":["smoke","render"],"models":[{"id":"trellis","message":"Test GPU"}]}"""), "pc", "pair", "Gateway", false)
        assertEquals("Test GPU", caps.setup)
        val sample = row.copy(engine = caps, operation = "smoke")
        assertEquals(setOf("id", "operation"), sample.payload(emptyList()).keys)
        assertThrows(IllegalArgumentException::class.java) { sample.copy(refs = 1).payload(listOf("user input")) }
        assertThrows(IllegalArgumentException::class.java) { row.copy(engine = caps, refs = 1).payload(listOf("user input")) }
        assertThrows(IllegalArgumentException::class.java) { sample.copy(engine = global).payload(emptyList()) }
    }

    @Test
    fun onlyThePersistedJobCanAdvanceAndCompletionStillNeedsBytes() {
        val pending = row.copy(remote = "3d-123", phase = "running")
        fun state(status: String) = pending.reconcile(doc("""{"id":"3d-123","status":"$status","progress":120}"""))
        assertThrows(IllegalArgumentException::class.java) { pending.reconcile(doc("""{"id":"3d-wrong","status":"completed"}""")) }
        assertEquals(100, state("running").percent)
        assertTrue(state("in_progress").active)
        assertEquals("downloading", state("completed").phase)
        assertFalse(state("failed").active)
        assertFalse(state("expired").active)
        assertFalse(state("cancelled").active)
        assertTrue(pending.copy(phase = "paused").canResume)
        assertFalse(pending.copy(phase = "paused", remote = "").canResume)
        assertEquals(pending, Json.decodeFromString<MeshRecord>(Json.encodeToString(MeshRecord.serializer(), pending)))
    }

    @Test
    fun localReceiptsShowActualDeviceAndReducedExportLimitations() {
        val receipt = meshReceipt("turntable", doc("""{"device":"CPU","deviceName":"Threadripper","renderer":"Cycles","requestedDevice":"auto","fallbackReason":"GPU unavailable","samples":16,"frames":24,"size":1024}"""))
        listOf("CPU", "Threadripper", "Cycles", "GPU unavailable", "16 samples", "24 frames", "1024 px").forEach { assertTrue(it in receipt) }
        assertTrue("Geometry only" in meshReceipt("usdz", doc("""{"geometryOnly":true}""")))
        assertFalse("null" in meshReceipt("render", doc("""{"fallbackReason":null}""")))
    }

    @Test
    fun staleDiscoveryCannotAuthorizeSendingToADifferentOrMoreExpensiveEngine() {
        row.confirmCurrentOffer(global.copy(textPrice = "1.40"))
        assertThrows(IllegalStateException::class.java) { row.confirmCurrentOffer(global.copy(textPrice = "1.5")) }
        assertThrows(IllegalStateException::class.java) { row.confirmCurrentOffer(global.copy(uid = "another")) }
        assertThrows(IllegalStateException::class.java) { row.copy(refs = 4).confirmCurrentOffer(global.copy(multi = false)) }
        assertThrows(IllegalStateException::class.java) { row.copy(refs = 1).confirmCurrentOffer(global.copy(imagePrice = "1.8")) }
        val pc = row.copy(engine = local, refs = 1)
        pc.confirmCurrentOffer(local)
        assertThrows(IllegalStateException::class.java) { pc.confirmCurrentOffer(local.copy(operations = listOf("smoke"))) }
    }

    @get:Rule val folder = TemporaryFolder()

    @Test
    fun stoppingOrRecoveringAJobPurgesTemporaryPhotosWithoutDeletingOutput() {
        val library = MeshLibrary(folder.root)
        val dir = library.directory(row.id).also { it.mkdirs() }
        val refs = (0..3).map { File(dir, "ref-$it").apply { writeText("photo") } }
        val result = File(dir, "model.glb").apply { writeText("art") }
        library.purgeInputs(row)
        assertTrue(refs.all(File::exists))
        library.purgeInputs(row.copy(phase = "stopped"))
        assertFalse(refs.any(File::exists))
        assertTrue(result.exists())
    }

    private fun archive(count: Int = 8, alternate: String? = null, side: Int = 512): File {
        val file = folder.newFile()
        ZipOutputStream(file.outputStream()).use { zip ->
            repeat(count) { index ->
                val pixels = ByteBuffer.allocate(64).apply {
                    putLong(-8552249625308161526L)
                    putInt(13)
                    putInt(0x49484452)
                    putInt(side)
                    putInt(side)
                    putInt(index)
                }.array()
                val name = if (index == 0 && alternate != null) alternate else "frame-" + index.toString().padStart(3, '0') + ".png"
                zip.putNextEntry(
                    ZipEntry(name).apply {
                        method = ZipEntry.STORED
                        size = pixels.size.toLong()
                        compressedSize = size
                        crc = CRC32().apply { update(pixels) }.value
                    }
                )
                zip.write(pixels)
                zip.closeEntry()
            }
        }
        return file
    }

    @Test
    fun turntableAcceptsOnlyNumberedFramesWithExpectedHeadersAndBoundedMemory() {
        val frames = MeshFrames(archive(), 8, 512)
        frames.validate()
        assertEquals(7, ByteBuffer.wrap(frames.read(7)).getInt(24))
        assertEquals(4, MeshFrames(archive(), 48, 1024).sample)
        assertThrows(IllegalArgumentException::class.java) { frames.read(8) }
        for (bad in listOf(archive(7), archive(9), archive(alternate = "../other.png"), archive(side = 2048))) {
            assertThrows(IllegalArgumentException::class.java) { MeshFrames(bad, 8, 512).validate() }
        }
    }
}
