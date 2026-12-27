package dev.chungjungsoo.gptmobile.studio

import kotlinx.coroutines.runBlocking
import okhttp3.RequestBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioCloudOcrTest {
    private class Capture(val response: String, override val account: String = "my-vision") : FreeHttp {
        override val key = "fixture-api-key"
        var calls = 0
        var address = ""
        var payload = ""
        var auth = ""

        override suspend fun call(url: String, body: RequestBody?, headers: Map<String, String>): ByteArray {
            calls++
            address = url
            auth = headers.keys.single()
            assertEquals(key, headers.values.single())
            payload = Buffer().apply { checkNotNull(body).writeTo(this) }.readUtf8()
            assertFalse(key in address || key in payload)
            return response.encodeToByteArray()
        }

        override suspend fun delete(url: String, headers: Map<String, String>): ByteArray = error("Unexpected delete")
        override suspend fun download(url: String): ByteArray = error("Unexpected secondary request")
    }

    @Test
    fun googleUsesSingleTextFeatureAndStripsUnsafeFormatting() = runBlocking {
        val transport = Capture("""{"responses":[{"fullTextAnnotation":{"text":"Hello\nWorld\u202e"}}]}""")
        assertEquals("Hello\nWorld", StudioCloudOcr.recognize(transport, "googlevision", byteArrayOf(1, 2, 3)))
        assertEquals(1, transport.calls)
        assertEquals("X-Goog-Api-Key", transport.auth)
        val request = studioDocument(transport.payload).listAt("requests").single()
        assertEquals("DOCUMENT_TEXT_DETECTION", request.listAt("features").single().textAt("type"))
        assertEquals("AQID", request.objectAt("image").textAt("content"))
    }

    @Test
    fun azureProcessesAllLinesAndBindsTheEndpointToOneResource() = runBlocking {
        val transport = Capture("""{"readResult":{"blocks":[{"lines":[{"text":"one"}]},{"lines":[{"text":"two"}]}]}}""")
        assertEquals("one\ntwo", StudioCloudOcr.recognize(transport, "azurevision", "data".encodeToByteArray()))
        assertEquals("Ocp-Apim-Subscription-Key", transport.auth)
        assertEquals("data", transport.payload)
        assertTrue(transport.address.startsWith("https://my-vision.cognitiveservices.azure.com/computervision/imageanalysis:analyze?"))
        assertTrue(transport.address.endsWith("&features=read"))
        assertFalse(freeSource("azurevision").permits("other.cognitiveservices.azure.com", "my-vision"))
    }

    @Test
    fun ocrSpaceUsesMultipartFileAndRefusesOversizedPhotos() = runBlocking {
        val transport = Capture("""{"IsErroredOnProcessing":false,"OCRExitCode":1,"ParsedResults":[{"ParsedText":"done"}]}""")
        assertEquals("done", StudioCloudOcr.recognize(transport, "ocrspace", byteArrayOf(1)))
        assertEquals("https://api.ocr.space/parse/image", transport.address)
        assertEquals("apikey", transport.auth)
        assertTrue("name=\"file\"" in transport.payload && "photo.jpg" in transport.payload)
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { StudioCloudOcr.recognize(transport, "ocrspace", ByteArray(1_000_001)) }
        }
        assertEquals(1, transport.calls)
    }

    @Test
    fun providerErrorsAndUnsafeAccountsNeverProduceSuccessfulText() {
        val transport = Capture("""{"responses":[{"error":{"message":"bad key"}}]}""", "evil.invalid/attack")
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { StudioCloudOcr.recognize(transport, "azurevision", byteArrayOf(1)) }
        }
        assertEquals(0, transport.calls)
        assertThrows(IllegalStateException::class.java) {
            runBlocking { StudioCloudOcr.recognize(transport, "googlevision", byteArrayOf(1)) }
        }
        assertEquals(1, transport.calls)
    }

    @Test
    fun privateAndDisabledModesBlockAllProfilesAndFreeOnlyBlocksMeteredProfiles() {
        val prefs = StudioDefaults(freeProviders = true)
        for (source in freeSources.filter { it.analysis }) {
            assertFalse(StudioCloudOcr.eligible(source, prefs, true))
            assertFalse(StudioCloudOcr.eligible(source, prefs.copy(freeProviders = false), false))
            assertFalse(StudioCloudOcr.eligible(source, prefs.copy(imageEnabled = false), false))
            assertEquals(!source.metered, StudioCloudOcr.eligible(source, prefs.copy(freeOnly = true), false))
        }
        assertFalse(StudioCloudOcr.eligible(freeSource("cloudinary"), prefs, false))
        assertTrue(StudioCloudOcr.eligible(freeSource("ocrspace"), prefs, false))
    }
}
