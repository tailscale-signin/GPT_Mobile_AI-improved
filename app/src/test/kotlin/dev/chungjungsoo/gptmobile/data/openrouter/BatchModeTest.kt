package dev.chungjungsoo.gptmobile.data.openrouter

import dev.chungjungsoo.gptmobile.domain.model.OpenRouterSettings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class BatchModeTest {
    private val model = OpenRouterModelItem(
        id = "studio/model:batch",
        name = "Studio",
        pricing = OpenRouterPricing(prompt = "0.000000025", completion = "2.5e-6"),
        architecture = Json.parseToJsonElement("""{"input_modalities":["text","image"],"output_modalities":["text"]}""").jsonObject
    )

    @Test
    fun onlyPricedBatchTextVariantsAreSelectable() {
        val catalog = listOf(
            model.copy(id = "studio/model", pricing = OpenRouterPricing("1", "2")),
            model.copy(id = "studio/model:free"),
            model.copy(id = "studio/model:free:batch"),
            model.copy(id = "studio/missing:batch", pricing = OpenRouterPricing("1")),
            model.copy(id = "studio/bad:batch", pricing = OpenRouterPricing("-1", "0")),
            model.copy(id = "studio/invalid:batch", pricing = OpenRouterPricing("0", "NaN")),
            model.copy(id = "studio/unknown:batch", architecture = null),
            model.copy(id = "studio/images:batch", architecture = Json.parseToJsonElement("""{"input_modalities":["text"],"output_modalities":["image"]}""").jsonObject),
            model.copy(id = "studio/audio:batch", architecture = Json.parseToJsonElement("""{"input_modalities":["audio"],"output_modalities":["text"]}""").jsonObject),
            model,
            model
        )
        assertEquals(listOf(BatchModeModel("studio/model:batch", "Studio", "0.025", "2.5")), batchModeModels(catalog))
        assertEquals("studio/model", batchModeModels(listOf(model.copy(name = " "))).single().title)
    }

    @Test
    fun requestsKeepSourceLineIdsAndLiteralTextWithoutSharingHistory() {
        val prompt = "  \"quoted\" café 🐈  "
        val rows = batchModeRequests("$prompt\r\n \r\n$prompt\n", 2)
        assertEquals(listOf("row-1", "row-3"), rows.map { it.customId })
        rows.forEach { row ->
            assertEquals(1, row.body.length())
            val messages = row.body.getJSONArray("messages")
            assertEquals(1, messages.length())
            assertEquals("user", messages.getJSONObject(0).getString("role"))
            assertEquals(prompt, messages.getJSONObject(0).getString("content"))
        }
    }

    @Test
    fun emptyOversizeAndExcessInputAreRejectedBeforeSubmission() {
        assertThrows(IllegalArgumentException::class.java) { batchModeRequests(" \n\t", 2) }
        assertThrows(IllegalArgumentException::class.java) { batchModeRequests("A\nB\nC", 2) }
        assertThrows(IllegalArgumentException::class.java) { batchModeRequests("A", 0) }
        assertThrows(IllegalArgumentException::class.java) { batchModeRequests("A", 1001) }
        assertThrows(IllegalArgumentException::class.java) { batchModeRequests("A".repeat(BATCH_MODE_MAX_CHARS + 1), 1) }
        assertEquals(1, batchModeRequests("A".repeat(BATCH_MODE_MAX_CHARS), 1).size)
    }

    @Test
    fun onlyCompatibleCommittedRoutingCanUseBatch() {
        val settings = OpenRouterSettings(apiKey = "")
        assertNull(batchModeBlockReason(settings))
        assertNull(batchModeBlockReason(settings.copy(routing = OpenRouterProviderRouting(only = listOf("provider"), allowFallbacks = false))))
        assertNotNull(batchModeBlockReason(settings.copy(batchingEnabled = false)))
        assertNotNull(batchModeBlockReason(settings.copy(noRemoteResponseStorage = true)))
        assertNotNull(batchModeBlockReason(settings.copy(baseUrl = "https://eu.openrouter.ai/api/v1")))
        assertNotNull(batchModeBlockReason(settings.copy(baseUrl = "https://openrouter.ai.example.org/api/v1")))
        listOf(
            OpenRouterProviderRouting(zdr = true),
            OpenRouterProviderRouting(dataCollection = "deny"),
            OpenRouterProviderRouting(ignore = listOf("provider")),
            OpenRouterProviderRouting(maxPrice = OpenRouterMaxPrice(prompt = JsonPrimitive(1))),
            OpenRouterProviderRouting(only = listOf(""))
        ).forEach { assertNotNull(batchModeBlockReason(settings.copy(routing = it))) }
    }
}
