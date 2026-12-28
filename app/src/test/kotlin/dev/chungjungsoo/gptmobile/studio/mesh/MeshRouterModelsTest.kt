package dev.chungjungsoo.gptmobile.studio.mesh

import dev.chungjungsoo.gptmobile.data.network.protectMeshSubmission
import java.io.DataOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MeshRouterModelsTest {
    @get:Rule val folder = TemporaryFolder()

    private val text = """
        {
          "id":"fixture/text","name":"Text mesh",
          "input_modalities":[{"type":"text"}],
          "pricing":{"request":"0.80","image_request":"0.5"},
          "max_prompt_characters":8,
          "supported_parameters":{"output_format":{"values":["glb"]}}
        }
    """.trimIndent()

    private val photo = """
        {
          "id":"fixture/photo","name":"Photo mesh",
          "input_modalities":[{"type":"image","supported_inputs":{
            "formats":{"values":["image/png"]},
            "side_length":{"min":256,"max":768},
            "max_content_size_bytes":{"value":900000},
            "max_total_content_size_bytes":{"value":1800000}
          }}],
          "output_modalities":[{"type":"3d","format":"glb"}],
          "pricing":{"request":"0.60"},
          "supported_parameters":{
            "enable_pbr":{"type":"boolean"},"images":{"type":"boolean"},
            "face_count":{"type":"range","min":5000,"max":1500000}
          }
        }
    """.trimIndent()

    private fun doc(value: String) = Json.parseToJsonElement(value).jsonObject
    private fun catalog(vararg rows: String) = doc("""{"data":[${rows.joinToString()}]}""")
    private fun offers(vararg rows: String) = discoverRouterMeshes(catalog(*rows), "global", "revision", "Work")
    private fun job(engine: MeshEngine, photos: Int = 0) = MeshRecord(
        title = "Clay mug",
        engine = engine,
        operation = "generate",
        refs = photos
    )

    @Test
    fun chargeableCreationIsOneShotWithoutChangingItsBytesOrOtherTraffic() {
        val endpoint = "https://openrouter.ai/api/alpha/3d"
        val post = Request.Builder().url(endpoint).post("reviewed".toRequestBody()).build()
        val protected = post.protectMeshSubmission()
        val body = requireNotNull(protected.body)
        assertTrue(body.isOneShot())
        val bytes = Buffer()
        body.writeTo(bytes)
        assertEquals("reviewed", bytes.readUtf8())
        assertTrue(protected === protected.protectMeshSubmission())
        val poll = post.newBuilder().url("$endpoint/3d-id").get().build()
        val chat = post.newBuilder().url("https://openrouter.ai/api/v1/chat/completions").build()
        val other = post.newBuilder().url("https://example.org/api/alpha/3d").build()
        for (request in listOf(poll, chat, other)) assertTrue(request === request.protectMeshSubmission())
    }

    @Test
    fun stagedReferenceLimitsAreCheckedAgainBeforeUpload() {
        val offer = offers(photo).single()
        val image = File(folder.root, "ref-0")
        fun header(width: Int) {
            DataOutputStream(image.outputStream()).use {
                it.writeLong(0x89504E470D0A1A0AuL.toLong())
                it.writeInt(13)
                it.writeInt(0x49484452)
                it.writeInt(width)
                it.writeInt(512)
            }
        }
        header(512)
        offer.checkReferences(listOf(image))
        assertThrows(IllegalStateException::class.java) { offer.copy(maxImageBytes = 20).checkReferences(listOf(image)) }
        assertThrows(IllegalStateException::class.java) { offer.copy(maxTotalImageBytes = 30).checkReferences(listOf(image, image)) }
        for (width in listOf(255, 769)) {
            header(width)
            assertThrows(IllegalStateException::class.java) { offer.checkReferences(listOf(image)) }
        }
        image.writeBytes(ByteArray(40))
        assertThrows(IllegalStateException::class.java) { offer.checkReferences(listOf(image)) }
    }

    @Test
    fun oneProfileCanOfferDifferentInputsControlsPricesAndLimits() {
        val (first, second) = offers(text, photo)
        assertEquals(first.uid, second.uid)
        assertEquals("fixture/text", first.modelId)
        assertEquals("Text mesh", first.modelName)
        assertEquals("0.80", first.textPrice)
        assertEquals("", first.imagePrice)
        assertEquals(8, first.promptLimit)
        assertFalse(first.supportsFaces || first.pbr || first.multi)
        val body = job(first).payload(emptyList())
        assertEquals(setOf("model", "prompt", "output_format"), body.keys)
        assertEquals(first.modelId, body.str("model"))
        assertThrows(IllegalArgumentException::class.java) { job(first).copy(title = "Too many characters").payload(emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { job(first, 1).payload(listOf("F")) }

        assertEquals("", second.textPrice)
        assertEquals("0.60", second.imagePrice)
        assertEquals(5000, second.minFaces)
        assertEquals(100, offers(photo.replace("5000,", "1,")).single().minFaces)
        assertEquals(200000, second.maxFaces)
        assertEquals(900000, second.maxImageBytes)
        assertEquals(1800000, second.maxTotalImageBytes)
        assertEquals(256, second.minImageSide)
        assertEquals(768, second.maxImageSide)
        val image = job(second, 3).payload(listOf("F", "B", "L"))
        assertEquals("fixture/photo", image.str("model"))
        assertEquals("20000", image.str("face_count"))
        assertEquals("true", image.str("enable_pbr"))
        assertEquals("data:image/png;base64,F", image.str("image_url"))
        assertEquals(listOf("back_view", "left_view"), image.arr("images").map { it.jsonObject.str("role") })
        assertFalse("output_format" in image || "prompt" in image)
        assertThrows(IllegalArgumentException::class.java) { job(second).payload(emptyList()) }
    }

    @Test
    fun unsupportedOrAmbiguousOffersNeverFallBackToAnotherModel() {
        val incompatible = listOf(
            photo.replace("fixture/photo", "../photo"),
            photo.replace("image/png", "image/jpeg"),
            photo.replace("glb", "obj"),
            photo.replace("0.60", "NaN"),
            photo.replace("5000,", "300000,"),
            photo.replace("1500000", "100"),
            photo.replace("5000,", "1,").replace("1500000", "99"),
            photo.replace("256", "1025"),
            photo.replace("900000", "-1")
        )
        for (bad in incompatible) {
            assertEquals(listOf("fixture/text"), offers(bad, text).map { it.modelId })
        }
        assertEquals(listOf("fixture/photo"), offers(photo, text, text).map { it.modelId })
        val error = assertThrows(IllegalStateException::class.java) { offers(text, text) }
        assertTrue(error.message.orEmpty().startsWith("3D · "))
        assertThrows(IllegalStateException::class.java) { discoverMesh(catalog(photo), "global", "revision", "Work", true, "fixture/text") }
        assertThrows(IllegalStateException::class.java) { discoverMesh(catalog(text), "global", "revision", "Work", true) }
    }

    @Test
    fun reviewedModelSurvivesRestartAndReorderedDiscoveryWithoutSwitchingOrReplaying() {
        val offer = offers(text, photo).first().copy(reviewedRouting = doc("""{"data_collection":"deny"}"""))
        val saved = Json.encodeToString(MeshRecord.serializer(), job(offer))
        val restored = Json.decodeFromString<MeshRecord>(saved)
        val routing = requireNotNull(offer.reviewedRouting)
        fun upload(row: MeshRecord, current: JsonObject) = runBlocking {
            row.uploadBody(folder.root, routing) { path ->
                assertEquals("/alpha/3d/models", path)
                current
            }
        }
        val body = upload(restored, catalog(photo, text))
        assertEquals("fixture/text", body.str("model"))
        assertEquals(routing, body.obj("provider"))
        assertThrows(IllegalStateException::class.java) { upload(restored, catalog(photo)) }
        assertThrows(IllegalStateException::class.java) { upload(restored, catalog(text.replace("0.80", "0.90"))) }
        assertThrows(IllegalStateException::class.java) { restored.confirmCurrentOffer(offer.copy(modelId = "fixture/other")) }
        assertThrows(IllegalStateException::class.java) { restored.confirmCurrentOffer(offer.copy(supportsFaces = true)) }
        assertThrows(IllegalStateException::class.java) { restored.confirmCurrentOffer(offer.copy(promptLimit = 4)) }
        val picture = offers(photo).single()
        assertThrows(IllegalStateException::class.java) { job(picture, 1).confirmCurrentOffer(picture.copy(maxImageBytes = 1024)) }

        val stopping = restored.copy(phase = "sending").stopTracking()
        assertTrue(stopping.active && stopping.pauseAfterSubmit)
        val paused = stopping.acceptRouterTask("3d-accepted")
        assertEquals("3d-accepted", paused.remote)
        assertTrue(paused.canResume)
        assertFalse(paused.active || paused.pauseAfterSubmit)
        assertThrows(IllegalStateException::class.java) { upload(paused, catalog(text)) }
        assertThrows(IllegalStateException::class.java) { paused.acceptRouterTask("3d-repeated") }
        assertThrows(IllegalArgumentException::class.java) { stopping.acceptRouterTask("../bad") }
    }

    @Test
    fun legacyJobsStayBoundToHunyuanAndNewReceiptsSurviveDownloadFailures() {
        val legacy = Json.decodeFromString<MeshEngine>(
            """{"uid":"global","authority":"revision","name":"Work","cloud":true,"operations":["generate"],"textPrice":"1.40"}"""
        )
        assertEquals(HY_MODEL, job(legacy).payload(emptyList()).str("model"))
        val running = job(offers(text).single()).copy(phase = "sending").acceptRouterTask("3d-ok")
        val completed = """{"id":"3d-ok","status":"completed","model":"fixture/text","usage":{"cost":0.88}}"""
        assertThrows(IllegalArgumentException::class.java) { running.reconcile(doc(completed.replace("fixture/text", HY_MODEL))) }
        val saved = running.reconcile(doc(completed))
        assertEquals("OpenRouter · Text mesh · USD 0.88", saved.receipt)
        val failed = saved.afterFailure(null, true, 5, "Offline")
        assertTrue(failed.canResume)
        assertEquals(saved.receipt, failed.receipt)
        for (invalid in listOf("-1", "\"Infinity\"", "\"NaN\"", "null")) {
            val status = doc(completed.replace("0.88", invalid))
            assertEquals("OpenRouter · Text mesh", running.reconcile(status).receipt)
            assertEquals(saved.receipt, failed.copy(phase = "running").reconcile(status).receipt)
        }
    }
}
