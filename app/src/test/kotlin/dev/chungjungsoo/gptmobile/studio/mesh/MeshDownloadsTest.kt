package dev.chungjungsoo.gptmobile.studio.mesh

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MeshDownloadsTest {
    @Test
    fun knownDownloadsUseOnlyTheSelectedPCAndFixedRoute() {
        val rows = meshDownloads(
            Json.parseToJsonElement(
                """{"schemaVersion":1,"catalog":[
                    {"id":"kandinsky3d-geo","state":"installing","downloadGB":14.67,"progress":{"fileIndex":6,"fileCount":13}},
                    {"id":"direct3d-v3-1.1-int8","state":"paused","downloadGB":3.43},
                    {"id":"../unsafe","state":"available","downloadGB":1}]}"""
            ).jsonObject
        )
        assertTrue(validLocalMeshModelId("hi3d-v1-fp16"))
        assertEquals(2, rows.size)
        assertEquals("/gateway/3d/bundles/kandinsky3d-geo/pause", rows[0].path())
        assertTrue(rows[0].detail.startsWith("File 6 of 13"))
        assertEquals("/gateway/3d/bundles/direct3d-v3-1.1-int8/install", rows[1].path())
        assertTrue(runCatching { rows[1].copy(id = "https://unknown").path() }.isFailure)
        assertTrue(runCatching { rows[1].copy(state = "installed", verified = true).path() }.isFailure)
        assertTrue(runCatching { meshDownloads(Json.parseToJsonElement("{}").jsonObject) }.isFailure)
    }

    @Test
    fun installAllIsExplicitAndWeightsAloneDoNotQualify() {
        val rows = meshDownloads(
            Json.parseToJsonElement(
                """{"schemaVersion":1,"catalog":[
                    {"id":"$DEFAULT_LOCAL_MESH_MODEL","state":"installed","downloadGB":8.95,"verified":true},
                    {"id":"$MESH_REFINE","state":"installed","downloadGB":13.8,"verified":true,"generationVerified":true},
                    {"id":"all","state":"available","downloadGB":1}]}"""
            ).jsonObject
        )
        assertEquals(2, rows.size)
        assertEquals("Set up and test", rows[0].label)
        assertEquals("/gateway/3d/bundles/$DEFAULT_LOCAL_MESH_MODEL/install", rows[0].path())
        assertEquals("GPU tested", rows[1].label)
        assertTrue(runCatching { rows[1].path() }.isFailure)
        assertEquals("/gateway/3d/bundles/all/install", installAllMeshes.path())
        assertTrue(runCatching { rows[0].copy(id = "all").path() }.isFailure)
    }

    @Test
    fun gpuProofAndOutputAreSpecificToTheChosenModel() {
        val doc = Json.parseToJsonElement(
            """{"schemaVersion":1,"comfyui":true,"qualified":true,"operations":["generate","smoke"],
                "models":[{"id":"kandinsky3d-geo","ready":true},{"id":"direct3d-v3-1.1-int8","ready":false},
                {"id":"bad-id","ready":true}]}"""
        ).jsonObject
        val models = discoverLocalMeshes(doc, "pc", "private", "Windows")
        assertEquals(listOf(MESH_GEO, MESH_REFINE), models.map { it.modelId })
        assertEquals(listOf("smoke"), models[1].operations)
        val body = MeshRecord(operation = "generate", refs = 1, title = "Mug", engine = models[0]).payload(listOf("photo"))
        assertEquals(MESH_GEO, body.str("model"))
        assertFalse("texture_size" in body)
        assertTrue(meshReceipt("generate", body).contains("Kandinsky3D"))
        assertTrue(runCatching { discoverMesh(doc, "pc", "private", "Windows", false, "unknown") }.isFailure)
    }
}
