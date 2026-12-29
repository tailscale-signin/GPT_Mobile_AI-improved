package dev.chungjungsoo.gptmobile.studio

import java.io.IOException
import kotlinx.coroutines.test.runTest
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.RequestBody
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FreeVendorTest {
    private val png = byteArrayOf(0x89.toByte(), 80, 78, 71, 13, 10, 26, 10, 0, 0, 0, 13, 73, 72, 68, 82)
    private val photo = StudioInputs(listOf("YQ=="))
    private val job = "a".repeat(32)

    private fun request(provider: String, id: String = "cutout"): StudioRequest {
        val model = freeModels(freeSource(provider)).single { it.id == id }
        return StudioRequest(model, "A blue sky", model.operations.first(), List(model.minReferences) { "photo" })
    }

    private inner class Fake(
        provider: String,
        override val key: String = "test-credential",
        private val reply: (String, String?, Map<String, String>) -> ByteArray
    ) : FreeHttp {
        override val account = "demo"
        val downloads = mutableListOf<String>()
        val calls = mutableListOf<String>()
        private val source = freeSource(provider)

        override suspend fun call(url: String, body: RequestBody?, headers: Map<String, String>): ByteArray {
            assertTrue(source.permits(url.toHttpUrl().host))
            assertFalse(url.contains(key))
            val data = body?.let {
                checkNotNull(it.contentType())
                Buffer().apply { it.writeTo(this) }.readUtf8()
            }
            assertFalse(data.orEmpty().contains(key))
            calls += url
            return reply(url, data, headers)
        }

        override suspend fun delete(url: String, headers: Map<String, String>): ByteArray {
            assertEquals("api.imagekit.io", url.toHttpUrl().host)
            assertTrue(source.permits(url.toHttpUrl().host))
            assertEquals(Credentials.basic(key, ""), headers["Authorization"])
            calls += "DELETE $url"
            return byteArrayOf()
        }

        override suspend fun download(url: String): ByteArray {
            downloads += url
            return png
        }
    }

    @Test fun cutoutUploadsUseTheVendorsFieldAndCredentialScheme() = runTest {
        val endpoints = listOf(
            listOf("cutoutlabs", "/v1.0/removebg", "image_file", "X-Api-Key"),
            listOf("poof", "/v1/remove", "file", "X-Api-Key"),
            listOf("useknockout", "/remove", "file", "Authorization"),
            listOf("fapihub", "/v2/rembg/", "image", "ApiKey")
        )
        for ((provider, path, field, header) in endpoints) {
            val http = Fake(provider) { url, data, headers ->
                assertEquals(path, url.toHttpUrl().encodedPath)
                val expected = if (header == "Authorization") "Bearer test-credential" else "test-credential"
                assertEquals(mapOf(header to expected), headers)
                assertTrue(checkNotNull(data).contains("name=\"$field\"; filename=\"reference.png\""))
                png
            }
            assertArrayEquals(png, vendorRender(http, request(provider), photo, null) {}.single().bytes)
            assertEquals(1, http.calls.size)
        }
    }

    @Test fun ximilarValidatesTheRecordBeforeDownloadingItsUnsignedResult() = runTest {
        val result = "https://example.org/result.png"
        for (variant in listOf("fast", "precise")) {
            val request = request("ximilar", "cutout-$variant")
            var status = 400
            val http = Fake("ximilar") { url, data, headers ->
                assertEquals("/removebg/$variant/removebg", url.toHttpUrl().encodedPath)
                assertEquals("Token test-credential", headers["Authorization"])
                assertEquals("YQ==", studioDocument(checkNotNull(data)).listAt("records").single().textAt("_base64"))
                """{"records":[{"_status":{"code":$status},"_output_url":"$result"}]}""".toByteArray()
            }
            assertTrue(runCatching { vendorRender(http, request, photo, null) {} }.isFailure)
            assertTrue(http.downloads.isEmpty())
            status = 200
            vendorRender(http, request, photo, null) {}
            assertEquals(listOf(result), http.downloads)
        }
    }

    @Test fun lightCanvasSubmitsOnlyOnceAndNeverUpgradesTheTier() = runTest {
        val request = request("lightcanvas", "ming-transparent").copy(ratio = "16:9")
        for (quality in StudioQuality.entries) {
            val data = lightCanvasPayload(request.copy(quality = quality), StudioInputs())
            assertEquals("standard", data.textAt("quality"))
            assertEquals("ming-image-0.2-design", data.textAt("model"))
            assertEquals("transparent", data.textAt("background"))
            assertEquals("16:9", data.textAt("aspect"))
        }
        var polls = 0
        val http = Fake("lightcanvas") { url, body, headers ->
            assertEquals("Bearer test-credential", headers["Authorization"])
            when (url.toHttpUrl().encodedPath) {
                "/v1/usage" -> """{"remaining":1}""".toByteArray()
                "/v1/jobs" -> {
                    assertEquals("text", studioDocument(checkNotNull(body)).textAt("mode"))
                    """{"id":"$job"}""".toByteArray()
                }
                "/v1/jobs/$job" -> when (polls++) {
                    0 -> throw IOException()
                    1 -> """{"state":"queued","jobs_ahead":2,"estimated_wait_seconds":5}""".toByteArray()
                    else -> """{"state":"done"}""".toByteArray()
                }
                "/v1/results/$job" -> png
                else -> error(url)
            }
        }
        val progress = mutableListOf<StudioProgress>()
        val output = vendorRender(http, request, StudioInputs(), null) { progress += it }.single()
        assertArrayEquals(png, output.bytes)
        assertTrue(progress.any { it.etaSeconds == 5 && it.remoteId == job })
        assertEquals(1, http.calls.count { it.endsWith("/jobs") })
    }

    @Test fun lightCanvasRemixResumesWithoutUploadingAgain() = runTest {
        val request = request("lightcanvas", "z-image-remix-transparent")
        val payload = lightCanvasPayload(request, photo)
        assertEquals("remix", payload.textAt("mode"))
        assertEquals("YQ==", payload.textAt("image"))
        val http = Fake("lightcanvas") { url, body, _ ->
            when (url.toHttpUrl().encodedPath) {
                "/v1/jobs/$job" -> """{"state":"done"}""".toByteArray()
                "/v1/results/$job/transparent" -> {
                    assertEquals("", body)
                    png
                }
                else -> error(url)
            }
        }
        assertTrue(runCatching { vendorRender(http, request, StudioInputs(), "../jobs") {} }.isFailure)
        assertTrue(http.calls.isEmpty())
        vendorRender(http, request, StudioInputs(), job) {}
        assertEquals(2, http.calls.size)
    }

    @Test fun lightCanvasRequiresPositiveConfirmedFreeUsage() = runTest {
        val request = request("lightcanvas", "z-image-turbo")
        for (usage in listOf("{}", """{"remaining":0,"credits":100}""")) {
            val http = Fake("lightcanvas") { _, _, _ -> usage.toByteArray() }
            assertTrue(runCatching { vendorRender(http, request, StudioInputs(), null) {} }.isFailure)
            assertEquals(listOf("https://lightcanvasai.com/v1/usage"), http.calls)
        }
    }

    @Test fun imageKitSignsRelativePathsAndReservesTransformationUnits() {
        val url = signedImageKitUrl("demo", "private-demo", "tr:e-bgremove:f-png/demo.png", 2370528000L)
        assertEquals(
            "https://ik.imagekit.io/demo/tr:e-bgremove:f-png/demo.png?ik-t=2370528000&ik-s=1dd3aabc571be2ff441274388e440891cac35b7d",
            url
        )
        val paths = listOf(
            Triple("generate", 65, "ik-genimg-prompt-A%20blue%20sky"),
            Triple("edit", 50, "tr:e-edit-prompte-QSBibHVlIHNreQ%3D%3D"),
            Triple("variation", 25, "tr:e-genvar"),
            Triple("fill", 90, "tr:bg-genfill-prompte-QSBibHVlIHNreQ%3D%3D,w-1024,h-1024,cm-pad_resize"),
            Triple("cutout", 10, "tr:e-bgremove:f-png"),
            Triple("retouch", 5, "tr:e-retouch"),
            Triple("upscale", 5, "tr:e-upscale")
        )
        for ((id, units, path) in paths) {
            val request = request("imagekit", id)
            assertEquals(units, freeUnits(request))
            assertEquals("$path/demo.png", imageKitPath(request, "demo.png"))
        }
    }

    @Test fun imageKitDeletesPrivateSourcesAfterPendingOrFailedRenders() = runTest {
        for (fail in listOf(true, false)) {
            var name = ""
            var attempts = 0
            val http = Fake("imagekit") { url, body, headers ->
                if (url.startsWith("https://upload.imagekit.io/")) {
                    assertEquals(Credentials.basic("test-credential", ""), headers["Authorization"])
                    assertTrue(checkNotNull(body).contains("name=\"isPrivateFile\"\r\n\r\ntrue"))
                    name = Regex("nexus-[a-f0-9-]+[.]png").find(body)!!.value
                    """{"fileId":"123456789","filePath":"/$name"}""".toByteArray()
                } else {
                    assertTrue(headers.isEmpty())
                    assertTrue(url.startsWith("https://ik.imagekit.io/demo/tr:e-bgremove:f-png/$name?ik-t="))
                    if (fail) throw IOException()
                    if (attempts++ == 0) "<html>Pending</html>".toByteArray() else png
                }
            }
            val result = runCatching { vendorRender(http, request("imagekit"), photo, null) {} }
            assertEquals(fail, result.exceptionOrNull() is IOException)
            if (!fail) {
                assertArrayEquals(png, result.getOrThrow().single().bytes)
                assertEquals(2, attempts)
                assertEquals(http.calls[1], http.calls[2])
            }
            assertEquals("DELETE https://api.imagekit.io/v1/files/123456789", http.calls.last())
        }
    }

    @Test fun cloudinaryPreservesManagedReferencesAndCleansUpAfterGeneration() = runTest {
        val base = request("cloudinary", "auto")
        val edit = base.copy(operation = StudioOperation.EDIT, references = listOf("one", "two"))
        val uploads = mutableListOf<String>()
        val destroys = mutableListOf<String>()
        val http = Fake("cloudinary", "api:example-secret") { url, body, headers ->
            assertEquals(Credentials.basic("api", "example-secret"), headers["Authorization"])
            val data = checkNotNull(body)
            when (url.toHttpUrl().encodedPath) {
                "/v1_1/demo/image/upload" -> {
                    assertTrue(data.contains("name=\"type\"\r\n\r\nauthenticated"))
                    val name = Regex("nexus-[a-f0-9-]+").find(data)!!.value
                    uploads += name
                    """{"public_id":"$name","asset_id":"asset-000${uploads.size}","type":"authenticated"}""".toByteArray()
                }
                "/v2/generate/demo/image_to_image", "/v2/generate/demo/text_to_image" -> {
                    val json = studioDocument(data)
                    assertEquals("temporary", json.objectAt("target").textAt("target_type"))
                    assertEquals("economy", json.objectAt("model").textAt("preference"))
                    val refs = json.listAt("reference_images")
                    if (url.endsWith("/image_to_image")) {
                        assertEquals(listOf("asset-0001", "asset-0002"), refs.map { it.textAt("asset_id") })
                        assertTrue(refs.all { it.textAt("source_type") == "managed_asset" })
                    } else {
                        assertTrue(refs.isEmpty())
                    }
                    """{"data":{"assets":[{"secure_url":"https://res.cloudinary.com/image.png","model":{"id":"example"}}]}}""".toByteArray()
                }
                "/v1_1/demo/image/destroy" -> {
                    destroys += data.substringAfter("public_id=").substringBefore('&')
                    """{"result":"ok"}""".toByteArray()
                }
                else -> error(url)
            }
        }
        vendorRender(http, base, StudioInputs(), null) {}
        assertTrue(uploads.isEmpty())
        val output = vendorRender(http, edit, StudioInputs(listOf("YQ==", "Yg==")), null) {}.single()
        assertEquals("example", output.receipt.model)
        assertEquals(2, uploads.toSet().size)
        assertEquals(uploads, destroys)
        assertEquals(2, http.downloads.size)
    }

    @Test fun malformedOperationsAndResponsesFailClosed() = runTest {
        val http = Fake("poof") { _, _, _ -> """{"error":"out of quota"}""".toByteArray() }
        val request = request("poof")
        assertTrue(runCatching { vendorRender(http, request.copy(operation = StudioOperation.CREATE), photo, null) {} }.isFailure)
        assertTrue(runCatching { vendorRender(http, request, photo, job) {} }.isFailure)
        assertTrue(runCatching { vendorRender(http, request, StudioInputs(), null) {} }.isFailure)
        assertTrue(http.calls.isEmpty())
        assertTrue(runCatching { vendorRender(http, request, photo, null) {} }.isFailure)
        assertEquals(1, http.calls.size)
    }

    @Test fun bigModelPinsTheFreeModelAndAllSevenSizes() = runTest {
        val request = request("bigmodel", "cogview-3-flash")
        val sizes = mutableSetOf<String>()
        val http = Fake("bigmodel") { url, data, headers ->
            assertEquals("https://open.bigmodel.cn/api/paas/v4/images/generations", url)
            assertEquals("Bearer test-credential", headers["Authorization"])
            val body = studioDocument(checkNotNull(data))
            assertEquals("cogview-3-flash", body.textAt("model"))
            assertEquals("standard", body.textAt("quality"))
            sizes += checkNotNull(body.textAt("size"))
            """{"data":[{"url":"https://example.org/photo.png"}]}""".toByteArray()
        }
        for (ratio in request.model.ratios) {
            vendorRender(http, request.copy(ratio = ratio, quality = StudioQuality.ULTRA), StudioInputs(), null) {}
        }
        assertEquals(setOf("1024x1024", "1344x768", "768x1344", "1152x864", "864x1152", "1440x720", "720x1440"), sizes)
        assertEquals(7, http.downloads.size)
    }

    @Test fun nimRejectsPhotoUploadsAndFilteredArtifacts() = runTest {
        val request = request("nvidia", "flux-3-image-klein").copy(steps = 18)
        var reason = "CONTENT_FILTERED"
        val http = Fake("nvidia") { url, data, headers ->
            assertEquals("https://ai.api.nvidia.com/v1/genai/black-forest-labs/flux-3-image-klein", url)
            assertEquals("Bearer test-credential", headers["Authorization"])
            val body = studioDocument(checkNotNull(data))
            assertFalse("image" in body)
            assertEquals(18, body.intAt("steps"))
            assertEquals(1024, body.intAt("width"))
            val encoded = java.util.Base64.getEncoder().encodeToString(png)
            """{"artifacts":[{"finishReason":"$reason","base64":"$encoded"}]}""".toByteArray()
        }
        assertTrue(runCatching { vendorRender(http, request, photo, null) {} }.isFailure)
        assertTrue(http.calls.isEmpty())
        assertTrue(runCatching { vendorRender(http, request, StudioInputs(), null) {} }.isFailure)
        reason = "SUCCESS"
        assertArrayEquals(png, vendorRender(http, request, StudioInputs(), null) {}.single().bytes)
        assertTrue(http.downloads.isEmpty())
    }

    @Test fun modelScopePollsOnlyTheExistingGlobalTaskWithNoExtraChargeOnResume() = runTest {
        for (id in listOf("Tongyi-MAI/Z-Image-Turbo", "Qwen/Qwen-Image-2.1-Turbo")) {
            val request = request("modelscope", id)
            var polls = 0
            val http = Fake("modelscope") { url, data, headers ->
                assertEquals("Bearer test-credential", headers["Authorization"])
                when (url.toHttpUrl().encodedPath) {
                    "/v1/images/generations" -> {
                        assertEquals("true", headers["X-ModelScope-Async-Mode"])
                        assertEquals(id, studioDocument(checkNotNull(data)).textAt("model"))
                        """{"task_id":"$job"}""".toByteArray()
                    }
                    "/v1/tasks/$job" -> {
                        assertEquals(null, data)
                        assertEquals("image_generation", headers["X-ModelScope-Task-Type"])
                        if (polls++ == 0) {
                            """{"task_status":"RUNNING"}""".toByteArray()
                        } else {
                            """{"task_status":"SUCCEED","output_images":["https://example.org/image.jpg"]}""".toByteArray()
                        }
                    }
                    else -> error(url)
                }
            }
            assertTrue(runCatching { vendorRender(http, request, StudioInputs(), "../malformed") {} }.isFailure)
            assertTrue(http.calls.isEmpty())
            var saved: String? = null
            vendorRender(http, request, StudioInputs(), null) { saved = it.remoteId }
            assertEquals(job, saved)
            vendorRender(http, request, StudioInputs(), saved) {}
            assertEquals(1, http.calls.count { it.endsWith("/generations") })
            assertEquals(2, http.downloads.size)
        }
    }
}
