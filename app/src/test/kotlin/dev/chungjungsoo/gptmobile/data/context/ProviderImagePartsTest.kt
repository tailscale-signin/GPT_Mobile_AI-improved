package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterCatalogLimits
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterModelItem
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterTopProvider
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderImagePartsTest {
    private fun photo(data: String = "AQID") = """{"type":"image_url","image_url":{"url":"data:image/jpeg;base64,$data"}}"""
    private fun turn(parts: String) = """{"role":"user","content":[$parts]}"""
    private fun body(messages: String) = """{"messages":[$messages],"gateway":{"store_conversation":true}}"""

    @Test fun validatorRejectsSilentLossIncludingReplayedToolPhotos() {
        val text = turn("""{"type":"text","text":"What does this photo mean?"}""")
        val valid = turn(photo())
        val failures = listOf(
            body(text) to listOf(1),
            body(turn("")) to listOf(1),
            body(valid) to listOf(2),
            body("$text,$valid") to listOf(1),
            body("$valid,$text") to listOf(0, 1),
            body(turn(photo(""))) to listOf(1),
            body(turn(photo("!!!!"))) to listOf(1),
            """{"contents":[{"role":"user","parts":[{"text":"photo"}]}]}""" to listOf(1),
            """{"input":[{"role":"user","content":[{"type":"input_image","file_id":""}]}]}""" to listOf(1)
        )
        for ((payload, counts) in failures) {
            assertThrows(IllegalArgumentException::class.java) { ProviderMessageValidator.validate(payload, expectedUserImages = counts) }
        }
        ProviderMessageValidator.validate(body("$text,$valid,$valid"), expectedUserImages = listOf(0, 1))
    }

    @Test fun countsAllSupportedProviderPhotoRepresentationsInOrder() {
        for (payload in listOf(
            body(turn("${photo()},${photo()}")),
            body(turn("""{"type":"image","source":{"type":"file","file_id":"file1"}},{"type":"image","source":{"type":"base64","media_type":"image/png","data":"AQID"}}""")),
            """{"input":[{"role":"user","content":[{"type":"input_image","file_id":"file1"},{"type":"input_image","image_url":"data:image/png;base64,AQID"}]}]}""",
            """{"contents":[{"role":"user","parts":[{"inline_data":{"mime_type":"image/png","data":"AQID"}},{"fileData":{"mimeType":"image/jpeg","fileUri":"files/test"}}]}]}"""
        )) {
            ProviderMessageValidator.validate(payload, expectedUserImages = listOf(2))
            assertEquals(2, ProviderImageParts.estimateFor(payload)?.imageCount)
        }
    }

    @Test fun base64IsTransferBytesAndVisionReserveWhileQuotedDataRemainsText() {
        val bytes = Base64.getEncoder().encodeToString(ByteArray(1024 * 1024))
        val payload = body(turn(photo(bytes)))
        val measured = RequestAdmission.estimate(payload)
        val textBytes = payload.toByteArray().size - bytes.length
        assertEquals(2048L + (textBytes + 2) / 3, measured.promptTokens)
        assertEquals(measured.promptTokens / 4, measured.uncertaintyTokens)
        assertEquals(bytes.length.toLong(), ProviderImageParts.estimateFor(payload)?.inlineBytes)
        val quote = body(turn("""{"type":"text","text":"data:image/jpeg;base64,$bytes"}"""))
        assertEquals((quote.length + 2L) / 3, RequestAdmission.estimate(quote).promptTokens)
        val audio = """{"contents":[{"role":"user","parts":[{"inline_data":{"mime_type":"audio/wav","data":"AQID"}}]}]}"""
        assertEquals((audio.length + 2L) / 3, RequestAdmission.estimate(audio).promptTokens)
    }

    @Test fun exactPrimaryAndFallbackBothRequireImageInput() {
        val vision = OpenRouterModelItem(
            id = "vision",
            contextLength = 16384,
            topProvider = OpenRouterTopProvider(maxCompletionTokens = 4096),
            architecture = Json.parseToJsonElement("""{"input_modalities":["text","image"]}""").jsonObject
        )
        val text = vision.copy(id = "text", architecture = Json.parseToJsonElement("""{"input_modalities":["text"]}""").jsonObject)
        try {
            OpenRouterCatalogLimits.remember(listOf(vision, text, vision.copy(id = "alt")))
            OpenRouterCatalogLimits.requireImageInput(null, "vision")
            for (model in listOf("text", "unknown")) {
                val error = assertThrows(IllegalArgumentException::class.java) { OpenRouterCatalogLimits.requireImageInput(null, model) }
                assertTrue(error.message.orEmpty().contains("IMAGE_INPUT"))
            }
            assertThrows(IllegalArgumentException::class.java) { OpenRouterCatalogLimits.requireImageInput("https://custom.example", "vision") }
            assertEquals(listOf("alt"), OpenRouterCatalogLimits.compatibleFallbacks(null, "vision", listOf("text", "alt"), 3000, 1024, false, requiresImages = true))
            OpenRouterCatalogLimits.remember(listOf(vision), monotonicMillis = System.nanoTime() / 1_000_000 - OpenRouterCatalogLimits.MAX_AGE_MILLIS - 1L)
            assertThrows(IllegalArgumentException::class.java) { OpenRouterCatalogLimits.requireImageInput(null, "vision") }
        } finally {
            OpenRouterCatalogLimits.remember(emptyList())
        }
    }
}
