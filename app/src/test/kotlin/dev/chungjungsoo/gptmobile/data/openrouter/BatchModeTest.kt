package dev.chungjungsoo.gptmobile.data.openrouter

import dev.chungjungsoo.gptmobile.domain.model.OpenRouterSettings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34, 36])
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
    fun publishedOffersAreLimitedToExactAccountBasesAndKeepTheirOwnPrices() {
        val base = model.copy(id = "studio/model", pricing = OpenRouterPricing("0.01", "0.02"))
        val published = listOf(model, model.copy(id = "other/model:batch"), base)
        val extra = supplementalBatchOffers(listOf(base), published)
        assertEquals(listOf(model), extra)
        assertEquals(extra, supplementalBatchOffers(listOf(base.copy(pricing = null)), published))
        assertEquals("0.025", batchModeModels(extra).single().inputPrice)
        assertTrue(supplementalBatchOffers(emptyList(), published).isEmpty())
        assertTrue(supplementalBatchOffers(listOf(base.copy(id = "studio/model:free")), published).isEmpty())
        assertTrue(supplementalBatchOffers(listOf(base, model), published).isEmpty())
        assertTrue(supplementalBatchOffers(listOf(base), listOf(base)).isEmpty())
        assertTrue(supplementalBatchOffers(listOf(base), published + model.copy(pricing = base.pricing)).isEmpty())
        assertTrue(supplementalBatchOffers(listOf(base), listOf(model.copy(architecture = null))).isEmpty())
    }

    @Test
    fun partialAccountCatalogDiscoversOnlyMissingPaidVariants() {
        val base = model.copy(id = "studio/next")
        val next = model.copy(id = "studio/next:batch")
        val account = listOf(model, model.copy(id = "studio/model"), base, model.copy(id = "studio/free:free"))
        assertEquals(setOf(next.id), missingBatchVariants(account))
        val extra = supplementalBatchOffers(account, listOf(model.copy(pricing = null), next, next))
        assertEquals(listOf(next), extra)
        assertTrue(missingBatchVariants(account + extra).isEmpty())
        assertEquals(listOf(model.id, next.id), batchModeModels(account + extra).map { it.id })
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

    @Test
    fun pricesExpireAfterFifteenMinutesAndRejectInvalidClockValues() {
        assertEquals(0L, batchPriceLifetimeMs(null, 100))
        assertEquals(0L, batchPriceLifetimeMs(101, 100))
        assertEquals(0L, batchPriceLifetimeMs(Long.MIN_VALUE, Long.MAX_VALUE))
        assertEquals(900_001L, batchPriceLifetimeMs(100, 100))
        assertEquals(1L, batchPriceLifetimeMs(100, 900_100))
        assertEquals(0L, batchPriceLifetimeMs(100, 900_101))
    }

    @Test
    fun routingShortcutMatchesTheRequiredAction() {
        val settings = OpenRouterSettings(apiKey = "")
        assertNull(batchModeBlock(settings))
        assertEquals(false, batchModeBlock(settings.copy(baseUrl = "https://eu.openrouter.ai/api/v1"))?.reviewRouting)
        assertEquals(true, batchModeBlock(settings.copy(batchingEnabled = false))?.reviewRouting)
        assertEquals(true, batchModeBlock(settings.copy(noRemoteResponseStorage = true))?.reviewRouting)
    }

    @Test
    fun clearedPricesAllowBatchButZeroIsStillALimit() {
        val routing = OpenRouterProviderRouting(maxPrice = OpenRouterMaxPrice(), allowFallbacks = false)
        val settings = OpenRouterSettings(apiKey = "", routing = routing)
        assertNull(batchModeBlockReason(settings))
        assertEquals(JsonPrimitive(false), OpenRouterPolicy.batch(routing, false)["allow_fallbacks"])
        val capped = routing.copy(maxPrice = OpenRouterMaxPrice(request = JsonPrimitive(0)))
        assertTrue(batchModeBlockReason(settings.copy(routing = capped))!!.contains("Maximum request price"))
        assertThrows(IllegalArgumentException::class.java) { OpenRouterPolicy.batch(capped, false) }
    }

    @Test
    fun batchListsActiveRestrictionsWithoutLeakingProviderNames() {
        val routing = OpenRouterProviderRouting(zdr = true, dataCollection = "deny", ignore = listOf("private-provider"))
        val settings = OpenRouterSettings(apiKey = "", routing = routing, noRemoteResponseStorage = true)
        val reason = requireNotNull(batchModeBlockReason(settings))
        assertTrue(reason.contains("No remote response storage"))
        assertTrue(reason.contains("Zero data retention"))
        assertTrue(reason.contains("Deny provider data collection"))
        assertTrue(reason.contains("Excluded providers"))
        assertTrue("private-provider" !in reason && "Maximum" !in reason)
        assertEquals(reason, assertThrows(IllegalArgumentException::class.java) { OpenRouterPolicy.batch(routing, true) }.message)
    }
}
