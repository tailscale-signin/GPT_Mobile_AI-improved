package dev.chungjungsoo.gptmobile.studio.mesh

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
