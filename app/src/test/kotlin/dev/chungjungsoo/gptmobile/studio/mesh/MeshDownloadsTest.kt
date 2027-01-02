package dev.chungjungsoo.gptmobile.studio.mesh

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MeshDownloadsTest {
    @Test
    fun partialSetupShowsRuntimeProgressWithoutAWeightIndex() {
        val rows = meshDownloads(
            Json.parseToJsonElement(
                """{"schemaVersion":1,"catalog":[
                    {"id":"$MESH_REFINE","state":"installed","downloadGB":13.8,"verified":true,"generationVerified":true},
                    {"id":"$MESH_GEO","state":"installing","downloadGB":18.48,"message":"Model 2 of 3 · Downloading ComfyUI",
                    "progress":{"phase":"downloading","downloadedBytes":100,"totalBytes":400}}]}"""
            ).jsonObject
        )
        assertEquals(1, rows.count { !it.verified })
        val active = rows.single { it.active }
        assertEquals(0.25f, active.fraction)
        assertEquals("Model 2 of 3 · Downloading ComfyUI", active.detail)
        assertEquals("/gateway/3d/bundles/$MESH_GEO/pause", active.path())
    }

    @Test
    fun downloadReceiptRecoversByReadingTheSelectedModelOnly() = runBlocking {
        val rows = meshDownloads(
            Json.parseToJsonElement(
                """{"schemaVersion":1,"catalog":[
                    {"id":"$MESH_REFINE","state":"installing","downloadGB":13.8,"progress":{
                    "phase":"downloading","downloadedBytes":3000000000,"totalBytes":6000000000}}]}"""
            ).jsonObject
        )
        assertEquals(0.5f, rows.single().fraction)
        val action = rows.single().copy(state = "available")
        val requests = mutableListOf<String?>()
        val waits = mutableListOf<Long>()
        val receipt = checkMeshDownload(action, {
            requests.add(it?.path())
            if (requests.size <= 2) throw IOException()
            rows
        }) { waits.add(it) }
        assertEquals(listOf("/gateway/3d/bundles/$MESH_REFINE/install", null, null), requests)
        assertEquals(listOf(3000L, 6000L), waits)
        assertEquals(rows, receipt)
        assertTrue(runCatching { checkMeshDownload(action, { listOf(action) }) {} }.isFailure)
        assertTrue(runCatching { checkMeshDownload(action, { listOf(action.copy(id = MESH_GEO, state = "installing")) }) {} }.isFailure)
        assertTrue(runCatching { checkMeshDownload(installAllMeshes, { rows }) {} }.isFailure)
    }

    @Test
    fun downloadRecoveryStopsWhenCancelledOrOffline() = runBlocking {
        var reads = 0
        val action = installAllMeshes
        val error = runCatching {
            checkMeshDownload(action, {
                reads++
                throw CancellationException()
            }) {}
        }.exceptionOrNull()
        assertTrue(error is CancellationException)
        assertEquals(1, reads)
        val commands = mutableListOf<MeshDownload?>()
        val result = runCatching {
            checkMeshDownload(action, {
                commands.add(it)
                throw IOException()
            }) {}
        }
        assertTrue(result.exceptionOrNull() is IOException)
        assertEquals(listOf(action, null, null), commands)
    }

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
