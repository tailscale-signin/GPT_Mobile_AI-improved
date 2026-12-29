package dev.chungjungsoo.gptmobile.studio.mesh

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.plugins.HttpTimeout
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TripoClientTest {
    @get:Rule val files = TemporaryFolder()

    private val key = "tsk_" + "test".repeat(8)
    private val taskId = "14696795-527d-4868-9d74-8e8934fe216e"
    private val balance = """{"code":0,"data":{"balance":40}}"""
    private val signed = "https://assets.invalid/mesh.glb?signature=private-fixture"
    private val row = MeshRecord(title = "Fixture object", operation = "generate", engine = tripoEngine("revision"))

    private fun directory(count: Int): File = files.newFolder().also { dir ->
        repeat(count) { index ->
            File(dir, "ref-$index").writeBytes(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10) + "fixture-$index".encodeToByteArray())
        }
    }

    private fun doc(text: String) = Json.parseToJsonElement(text).jsonObject

    private fun checkPayload(body: JsonObject, refs: Int, pbr: Boolean) {
        assertEquals("v3.5-20261108", body.str("model"))
        assertEquals(JsonPrimitive(true), body["texture"])
        assertEquals(JsonPrimitive(pbr), body["pbr"])
        assertEquals(JsonPrimitive(row.options.faces), body["face_limit"])
        assertEquals("standard", body.str("geometry_quality"))
        assertEquals("standard", body.str("texture_quality"))
        assertFalse(body.toString().contains(key))
        if (refs == 0) {
            assertEquals(row.title, body.str("prompt"))
            assertFalse("input" in body || "inputs" in body)
        } else {
            assertFalse("prompt" in body || body.toString().contains(row.title))
            if (refs == 1) {
                assertEquals("file_0", body.str("input"))
                assertFalse("inputs" in body)
            } else {
                assertFalse("input" in body)
                val expected = listOf("front", "back", "left", "right").take(refs).mapIndexed { index, angle ->
                    JsonObject(mapOf(angle to JsonPrimitive("file_$index")))
                }
                assertEquals(expected, body.arr("inputs").toList())
            }
        }
    }

    @Test
    fun zeroToFourReferencesUseOnlyTheChosenRouteAndOnePaidSubmission() = runBlocking {
        for (refs in 0..4) {
            val operation = when (refs) {
                0 -> "text-to-model"
                1 -> "image-to-model"
                else -> "multiview-to-model"
            }
            val type = operation.replace('-', '_')
            val pbr = refs % 2 == 0
            var uploads = 0
            var marked = 0
            val paths = mutableListOf<String>()
            val engine = MockEngine { request ->
                val path = request.url.encodedPath
                paths += path
                assertEquals("https://openapi.tripo3d.ai$path", request.url.toString())
                assertEquals("Bearer $key", request.headers[HttpHeaders.Authorization])
                when (path) {
                    "/v3/account/balance" -> {
                        assertEquals(HttpMethod.Get, request.method)
                        respond(balance)
                    }
                    "/v3/files" -> {
                        assertEquals(HttpMethod.Post, request.method)
                        assertEquals(0, marked)
                        assertEquals("multipart", request.body.contentType?.contentType)
                        val payload = request.body.toByteArray().decodeToString()
                        assertTrue(payload.contains("name=\"file\"") || payload.contains("name=file"))
                        assertTrue(payload.contains("image/png"))
                        assertTrue(payload.contains("fixture-$uploads"))
                        assertFalse(payload.contains(row.title) || payload.contains(key))
                        val index = uploads++
                        respond("""{"code":0,"data":{"file_token":"file_$index"}}""")
                    }
                    "/v3/generation/$operation" -> {
                        assertEquals(HttpMethod.Post, request.method)
                        assertEquals(refs, uploads)
                        assertEquals(1, marked)
                        checkPayload(doc(request.body.toByteArray().decodeToString()), refs, pbr)
                        respond("""{"code":0,"data":{"task_id":"$taskId"}}""")
                    }
                    "/v3/tasks/$taskId" -> {
                        assertEquals(HttpMethod.Get, request.method)
                        respond("""{"code":0,"data":{"task_id":"$taskId","type":"$type","status":"success","output":{"model_url":"$signed"}}}""")
                    }
                    else -> error("Unexpected request")
                }
            }
            HttpClient(engine) { install(HttpTimeout) }.use { http ->
                val client = TripoClient(http) { key }
                val pending = row.copy(refs = refs, options = row.options.copy(pbr = pbr))
                val id = client.submit(pending, directory(refs)) { marked++ }
                assertEquals(taskId, id)
                val data = client.task(id)
                assertEquals(taskId, data.str("task_id"))
                val result = pending.copy(phase = "running", remote = id).tripoProgress(data)
                assertEquals("downloading", result.phase)
                assertEquals("", result.file)
                val journal = Json.encodeToString(MeshRecord.serializer(), result)
                assertFalse(journal.contains(key) || journal.contains("private-fixture") || journal.contains("assets.invalid"))
            }
            assertEquals(listOf("/v3/account/balance") + List(refs) { "/v3/files" } + listOf("/v3/generation/$operation", "/v3/tasks/$taskId"), paths)
        }
    }

    @Test
    fun insufficientCreditsStopBeforeUploadingAnyPhoto() = runBlocking {
        val engine = MockEngine { request ->
            assertEquals("/v3/account/balance", request.url.encodedPath)
            respond("""{"code":0,"data":{"balance":0}}""")
        }
        HttpClient(engine) { install(HttpTimeout) }.use { http ->
            val client = TripoClient(http) { key }
            val failure = runCatching { client.submit(row.copy(refs = 1), directory(1)) { error("Unexpected submission") } }.exceptionOrNull()
            assertEquals(402, (failure as? TripoRejected)?.httpCode)
        }
        assertEquals(1, engine.requestHistory.size)
    }

    @Test
    fun authorizationRevokedDuringUploadStopsRemainingPhotosAndGeneration() = runBlocking {
        var authorized = true
        var marked = false
        val paths = mutableListOf<String>()
        val engine = MockEngine { request ->
            val path = request.url.encodedPath
            paths += path
            when (path) {
                "/v3/account/balance" -> respond(balance)
                "/v3/files" -> {
                    authorized = false
                    respond("""{"code":0,"data":{"file_token":"file_0"}}""")
                }
                else -> error("Unexpected submission")
            }
        }
        HttpClient(engine) { install(HttpTimeout) }.use { http ->
            val client = TripoClient(http) {
                check(authorized) { "Authorization withdrawn" }
                key
            }
            val result = runCatching { client.submit(row.copy(refs = 3), directory(3)) { marked = true } }
            assertTrue(result.isFailure)
        }
        assertFalse(marked)
        assertEquals(listOf("/v3/account/balance", "/v3/files"), paths)
    }

    @Test
    fun unauthorizedFileUploadDoesNotTriggerAnotherAttempt() = runBlocking {
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/v3/account/balance" -> respond(balance)
                "/v3/files" -> respond("""{"code":1000,"message":"$key"}""", HttpStatusCode.Unauthorized)
                else -> error("Unexpected submission")
            }
        }
        HttpClient(engine) { install(HttpTimeout) }.use { http ->
            val client = TripoClient(http) { key }
            val failure = runCatching { client.submit(row.copy(refs = 2), directory(2)) { error("Unexpected submission") } }.exceptionOrNull()
            assertEquals(401, (failure as? TripoRejected)?.httpCode)
            assertFalse(failure?.message.orEmpty().contains(key))
        }
        assertEquals(listOf("/v3/account/balance", "/v3/files"), engine.requestHistory.map { it.url.encodedPath })
    }

    @Test
    fun stoppingDuringThePaidRequestKeepsItsIdWithoutPollingOrRepeating() = runBlocking {
        assertEquals("stopped", row.stopTracking().phase)
        var saved = row
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/v3/account/balance" -> respond(balance)
                "/v3/generation/text-to-model" -> {
                    saved = saved.stopTracking()
                    assertTrue(saved.active && saved.pauseAfterSubmit)
                    val snapshot = Json.encodeToString(MeshRecord.serializer(), saved)
                    saved = Json.decodeFromString(MeshRecord.serializer(), snapshot)
                    assertEquals("failed", saved.afterFailure(null, true, 0, "Lost connection").phase)
                    respond("""{"code":0,"data":{"task_id":"$taskId"}}""")
                }
                else -> error("Unexpected request")
            }
        }
        HttpClient(engine) { install(HttpTimeout) }.use { http ->
            val id = TripoClient(http) { key }.submit(row, directory(0)) { saved = saved.copy(phase = "sending") }
            saved = saved.acceptTripoTask(id)
        }
        assertEquals(taskId, saved.remote)
        assertTrue(saved.canResume)
        assertFalse(saved.active || saved.pauseAfterSubmit)
        assertTrue(runCatching { saved.acceptTripoTask("other") }.isFailure)
        assertEquals(saved, saved.copy(phase = "running").stopTracking())
        assertEquals(listOf("/v3/account/balance", "/v3/generation/text-to-model"), engine.requestHistory.map { it.url.encodedPath })
    }

    @Test
    fun downloadFailureAndExpiredLinksRetainOnlyTheReportedCost() {
        val pending = row.copy(phase = "running", remote = taskId)
        val result = doc(
            """{"task_id":"$taskId","type":"text_to_model","status":"success","credits_consumed":37.5,"output":{"model_url":"$signed"}}"""
        )
        val downloading = pending.tripoProgress(result)
        val paused = downloading.afterFailure(null, true, 5, "Offline")
        assertTrue(paused.canResume)
        assertEquals("Tripo · H3.5 · 37.5 credits", paused.receipt)
        assertFalse(Json.encodeToString(MeshRecord.serializer(), paused).contains("private-fixture"))
        val retry = paused.copy(phase = "running", receipt = paused.receipt + " · 50 triangles · 1 materials")
        assertEquals(paused.receipt, retry.tripoProgress(JsonObject(result - "credits_consumed")).receipt)
        val missing = pending.tripoProgress(JsonObject(result - "output"))
        assertTrue(missing.canResume)
        assertEquals(paused.receipt, missing.receipt)
        val reserved = pending.tripoProgress(JsonObject(result + ("status" to JsonPrimitive("running"))))
        assertEquals("", reserved.receipt)
        val expired = JsonObject(result - "credits_consumed" - "output" + ("files_expired" to JsonPrimitive(true)))
        assertEquals(paused.receipt, paused.copy(phase = "running").tripoProgress(expired).receipt)
        assertEquals("Tripo · H3.5", tripoReceipt(JsonObject(mapOf("credits_consumed" to JsonPrimitive(signed)))))
    }

    @Test
    fun anUncertainPaidRequestIsNeverRetried() = runBlocking {
        var marks = 0
        var attempts = 0
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/v3/account/balance" -> respond(balance)
                "/v3/generation/text-to-model" -> {
                    attempts++
                    throw IOException("Connection lost after submission")
                }
                else -> error("Unexpected request")
            }
        }
        HttpClient(engine) { install(HttpTimeout) }.use { http ->
            val client = TripoClient(http) { key }
            assertTrue(runCatching { client.submit(row, directory(0)) { marks++ } }.isFailure)
        }
        assertEquals(1, attempts)
        assertEquals(1, marks)
    }

    @Test
    fun missingOrReplacedKeysAndUnrelatedResultsCannotCompleteTheReviewedJob() {
        row.checkTripo("revision")
        assertTrue(runCatching { row.checkTripo("replacement") }.isFailure)
        assertTrue(runCatching { row.checkTripo(null) }.isFailure)
        val pending = row.copy(phase = "running", remote = taskId)
        fun result(id: String = taskId, state: String = "success", expired: Boolean = false): JsonObject = doc(
            """{"task_id":"$id","type":"text_to_model","status":"$state","progress":47,"files_expired":$expired,"output":{"model_url":"$signed"}}"""
        )
        assertTrue(runCatching { pending.tripoProgress(result(id = "another-task")) }.isFailure)
        assertTrue(runCatching { pending.tripoProgress(JsonObject(result() + ("type" to JsonPrimitive("image_to_model")))) }.isFailure)
        val incomplete = pending.tripoProgress(JsonObject(result() - "output"))
        assertEquals("paused", incomplete.phase)
        assertEquals(taskId, incomplete.remote)
        assertTrue(incomplete.canResume)
        assertFalse(incomplete.active)
        assertEquals("", incomplete.file)
        val stale = JsonObject(result() + ("input" to doc("""{"model_version":"unreviewed"}""")))
        assertTrue(runCatching { pending.tripoProgress(stale) }.isFailure)
        assertEquals("failed", pending.tripoProgress(result(expired = true)).phase)
        assertEquals("failed", pending.tripoProgress(result(state = "failed")).phase)
        val running = pending.tripoProgress(result(state = "running"))
        assertTrue(running.active)
        assertEquals(47, running.percent)
    }
}
