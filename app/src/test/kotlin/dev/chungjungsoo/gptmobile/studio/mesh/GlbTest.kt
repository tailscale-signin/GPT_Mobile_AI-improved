package dev.chungjungsoo.gptmobile.studio.mesh

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GlbTest {
    @get:Rule val folder = TemporaryFolder()

    private val scene = """
        {"asset":{"version":"2.0"},
         "scene":0,"scenes":[{"nodes":[0]}],
         "nodes":[{"children":[1],"translation":[3,4,5]},{"mesh":0,"scale":[2,3,1]}],
         "meshes":[{"primitives":[{"attributes":{"POSITION":0,"TEXCOORD_0":2},"indices":1,"material":0}]}],
         "buffers":[{"byteLength":68}],
         "bufferViews":[
            {"buffer":0,"byteLength":60,"byteStride":20},
            {"buffer":0,"byteOffset":60,"byteLength":6}
         ],
         "accessors":[
            {"bufferView":0,"componentType":5126,"type":"VEC3","count":3},
            {"bufferView":1,"componentType":5123,"type":"SCALAR","count":3},
            {"bufferView":0,"byteOffset":12,"componentType":5126,"type":"VEC2","count":3}
         ],
         "materials":[{"pbrMetallicRoughness":{"baseColorFactor":[0.6,0.3,0.9,1],"metallicFactor":0.2}}]}
    """.trimIndent()

    private val data = ByteBuffer.allocate(68).order(ByteOrder.LITTLE_ENDIAN).apply {
        floatArrayOf(0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f).forEach { putFloat(it) }
        putShort(0).putShort(1).putShort(2)
    }.array()

    private fun fixture(doc: String = scene, bytes: ByteArray = data): File {
        val padded = (doc + " ".repeat((4 - doc.length % 4) % 4)).toByteArray()
        val result = ByteBuffer.allocate(28 + padded.size + bytes.size).order(ByteOrder.LITTLE_ENDIAN)
        result.putInt(0x46546C67).putInt(2).putInt(result.capacity())
        result.putInt(padded.size).putInt(0x4E4F534A).put(padded)
        result.putInt(bytes.size).putInt(0x004E4942).put(bytes)
        return folder.newFile().also { it.writeBytes(result.array()) }
    }

    @Test
    fun unusedVerticesCannotHideCollapsedFaces() {
        val repeated = fixture(bytes = data.clone().apply { this[64] = 1 })
        val collinear = fixture(bytes = ByteBuffer.wrap(data.clone()).order(ByteOrder.LITTLE_ENDIAN).putFloat(40, 2f).putFloat(44, 0f).array())
        for (file in listOf(repeated, collinear)) {
            assertThrows(IllegalArgumentException::class.java) { inspectGlb(file) }
            assertThrows(IllegalArgumentException::class.java) { readGlbScene(file) }
        }
    }

    @Test
    fun transformedIndexedInterleavedMeshMatchesInspection() {
        val file = fixture()
        val model = readGlbScene(file)
        assertEquals(GlbInfo(1, 1, 3, 2f, 3f, 0f), inspectGlb(file))
        assertEquals(model.info, inspectGlb(file))
        val part = model.parts.single()
        assertEquals(5f, part.vertices[GLB_VERTEX_FLOATS], 0f)
        assertEquals(7f, part.vertices[2 * GLB_VERTEX_FLOATS + 1], 0f)
        assertEquals(1f, part.vertices[GLB_VERTEX_FLOATS + 6], 0f)
        assertEquals(2, part.indices[2])
        assertEquals(0.2f, part.surface.metallic, 0f)
    }

    private val png = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGMQCaj4DwADNAHc8SieSgAAAABJRU5ErkJggg==")
    private fun textured(image: ByteArray = png): File {
        val bytes = data + image + ByteArray((4 - image.size % 4) % 4)
        val doc = scene.replace("\"byteLength\":68", "\"byteLength\":${bytes.size}")
            .replace(
                "\"bufferViews\":[",
                """
            "images":[{"mimeType":"image/png","bufferView":2}],"textures":[{"source":0}],
            "bufferViews":[
            """
            )
            .replace(
                "\"byteLength\":6}",
                """
            "byteLength":6},{"buffer":0,"byteOffset":68,"byteLength":${image.size}}
            """
            )
            .replace(
                "\"metallicFactor\":0.2",
                """
            "metallicFactor":0.2,"baseColorTexture":{"index":0},"metallicRoughnessTexture":{"index":0}
            """
            )
        return fixture(doc, bytes)
    }

    @Test
    fun embeddedPbrMapsAreLinkedToExactBufferRange() {
        val model = readGlbScene(textured())
        val material = model.parts.single().surface
        assertEquals(0, material.maps[0])
        assertEquals(0, material.maps[1])
        assertEquals(-1, material.maps[2])
        assertEquals(0, model.textures.single().image)
        assertEquals(png.size, model.images.single().remaining())
    }

    @Test
    fun textureBudgetAndSignaturesAreCheckedBeforeDecoding() {
        val huge = png.clone()
        ByteBuffer.wrap(huge).putInt(16, 32768)
        assertThrows(Exception::class.java) { inspectGlb(textured(huge)) }
        assertThrows(Exception::class.java) { inspectGlb(textured(ByteArray(png.size))) }
    }

    @Test
    fun reflectedRotationAndMatrixParentTransformAllVertices() {
        val rotation = scene.replace("\"scale\":[2,3,1]", "\"rotation\":[0,0,0.7071068,0.7071068],\"scale\":[-2,3,1]")
            .replace("\"translation\":[3,4,5]", "\"matrix\":[1,0,0,0,0,1,0,0,0,0,1,0,3,4,5,1]")
        val model = readGlbScene(fixture(rotation))
        assertEquals(3f, model.info.width, 0.0001f)
        assertEquals(2f, model.info.height, 0.0001f)
        assertEquals(1.5f, model.center[0], 0.0001f)
        assertEquals(3f, model.center[1], 0.0001f)
    }

    @Test
    fun sharedMeshCountsInstancesAndSupportsUnindexedTriangles() {
        val unindexed = scene.replace("\"indices\":1,", "").replace("\"children\":[1]", "\"mesh\":0,\"children\":[1]")
        val model = readGlbScene(fixture(unindexed))
        assertEquals(2, model.info.triangles)
        assertEquals(6, model.info.vertices)
        assertEquals(1, model.parts.first().indices[1])
    }

    @Test
    fun malformedGeometryAndSceneGraphNeverPassInspection() {
        val invalid = listOf(
            scene.replace("\"byteLength\":68", "\"byteLength\":68,\"uri\":\"https://invalid.example/data\""),
            scene.replace("\"byteLength\":60", "\"byteLength\":12"),
            scene.replace("\"byteOffset\":12", "\"byteOffset\":2147483644"),
            scene.replace("\"byteStride\":20", "\"byteStride\":4"),
            scene.replace("\"count\":3", "\"count\":2147483647"),
            scene.replace("\"children\":[1]", "\"children\":[0]"),
            scene.replace("\"children\":[1]", "\"children\":[1,1]"),
            scene.replace("\"indices\":1", "\"indices\":2"),
            scene.replace("\"material\":0", "\"material\":5"),
            scene.replace("\"material\":0", "\"mode\":5"),
            scene.replace("\"scene\":0", "\"extensionsRequired\":[\"KHR_draco_mesh_compression\"]"),
            scene.replace("\"accessors\":[", "\"accessors\":[" + "[".repeat(10000))
        )
        for ((i, doc) in invalid.withIndex()) {
            assertThrows("Fixture $i", Exception::class.java) { inspectGlb(fixture(doc)) }
        }
    }

    @Test
    fun corruptHeaderTruncationNonFiniteCoordinatesAndIndicesFail() {
        val wrongVertex = data.clone().apply { this[64] = 3 }
        val nan = data.clone()
        ByteBuffer.wrap(nan).order(ByteOrder.LITTLE_ENDIAN).putFloat(0, Float.NaN)
        val truncated = fixture().apply { writeBytes(readBytes().dropLast(4).toByteArray()) }
        val badHeader = fixture().apply { writeBytes(readBytes().also { it[1] = 0 }) }
        for (file in listOf(fixture(bytes = wrongVertex), fixture(bytes = nan), truncated, badHeader)) {
            assertThrows(Exception::class.java) { inspectGlb(file) }
        }
    }

    @Test fun reportsFirstUvChannelPerPrimitiveForTheChecker() {
        assertEquals(true, readGlbScene(fixture()).parts.single().hasUv)
        val plain = scene.replace(""","TEXCOORD_0":2""", "")
        assertEquals(false, readGlbScene(fixture(plain)).parts.single().hasUv)
    }

    @Test
    fun previewFitsTinyAssetsAndRetainsOriginalDimensionsAndBytes() {
        val tiny = data.clone()
        ByteBuffer.wrap(tiny).order(ByteOrder.LITTLE_ENDIAN).apply {
            putFloat(20, 1e-30f)
            putFloat(44, 2e-30f)
        }
        val file = fixture(
            scene.replace("\"translation\":[3,4,5]", "\"translation\":[0,0,0]")
                .replace("\"scale\":[2,3,1]", "\"scale\":[1,1,1]"),
            tiny
        )
        val original = file.readBytes()
        val model = readGlbScene(file)
        val info = model.info
        assertTrue(info.width > 0f && info.height > 0f)
        val layout = model.fitPreviewGeometry()
        val vertices = model.parts.single().vertices
        val positions = List(3) { i -> List(3) { axis -> vertices[i * GLB_VERTEX_FLOATS + axis] } }
        assertTrue(positions.flatten().all { it.isFinite() && it in -1f..1f })
        assertTrue(positions[1][0] > positions[0][0] && positions[2][1] > positions[0][1])
        assertEquals(0f, positions[0][0] + positions[1][0], 0.000001f)
        assertEquals(0f, positions[0][1] + positions[2][1], 0.000001f)
        assertEquals(info, model.info)
        assertEquals(info, inspectGlb(file))
        assertTrue(original.contentEquals(file.readBytes()))
        assertEquals(listOf(0), layout.drawOrder(FloatArray(16), materials = true))
    }

    @Test
    fun previewSubtractsLargeWorldOffsetsBeforeUploadingAndNormalizesNormals() {
        val far = scene.replace("\"translation\":[3,4,5]", "\"translation\":[900000000,900000000,900000000]")
            .replace("\"scale\":[2,3,1]", "\"scale\":[64,128,1]")
        val model = readGlbScene(fixture(far))
        val part = model.parts.single()
        part.vertices.put(3, Float.MAX_VALUE)
        part.vertices.put(4, Float.MAX_VALUE)
        val bounds = model.info
        model.fitPreviewGeometry()
        assertEquals(bounds, model.info)
        val buffer = part.vertices
        assertTrue(buffer[GLB_VERTEX_FLOATS] > buffer[0])
        assertEquals(0f, buffer[GLB_VERTEX_FLOATS] + buffer[0], 0.000001f)
        assertEquals(0f, buffer[2], 0.000001f)
        assertEquals(0.7071068f, buffer[3], 0.000001f)
        assertEquals(0.7071068f, buffer[4], 0.000001f)
        assertEquals(1f, buffer[GLB_VERTEX_FLOATS + 6], 0f)
        assertEquals(2, part.indices[2])
    }

    @Test
    fun transparentPartsFollowCameraDepthWithoutChangingOpaqueOrderOrBufferIndices() {
        val layout = GlbPreviewLayout(
            listOf("BLEND", "MASK", "BLEND", "OPAQUE", "BLEND"),
            listOf(floatArrayOf(0f, 0f, 1f), FloatArray(3), floatArrayOf(0f, 0f, -1f), FloatArray(3), FloatArray(3))
        )
        val front = FloatArray(16).apply { this[10] = 1f }
        val back = FloatArray(16).apply { this[10] = -1f }
        assertEquals(listOf(1, 3, 2, 4, 0), layout.drawOrder(front, materials = true))
        assertEquals(listOf(1, 3, 0, 4, 2), layout.drawOrder(back, materials = true))
        assertEquals((0..4).toList(), layout.drawOrder(front, materials = false))
    }
}
