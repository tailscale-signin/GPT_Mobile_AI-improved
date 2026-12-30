package dev.chungjungsoo.gptmobile.studio

import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterProviderRouting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioImageCatalogTest {
    @Test fun dedicatedModelsWinAndOnlyImageOutputChatModelsAreAdded() {
        val dedicated = StudioModel(StudioRoute.OPENROUTER, "vendor/dedicated", "Dedicated", "profile")
        val general = studioDocument(
            """{"data":[
                {"id":"vendor/dedicated","architecture":{"input_modalities":["text"],"output_modalities":["text","image"]}},
                {"id":"vendor/chat","architecture":{"input_modalities":["text","image"],"output_modalities":["text","image"]}},
                {"id":"vendor/vision","architecture":{"input_modalities":["text","image"],"output_modalities":["text"]}},
                {"id":"vendor/image-only","architecture":{"input_modalities":["text"],"output_modalities":["image"]}}
            ]}"""
        ).listAt("data")
        val result = mergeRouterImageCatalog(listOf(dedicated), general, "profile", "vendor/chat")
        assertEquals(listOf("vendor/chat", "vendor/dedicated"), result.map { it.id })
        assertTrue(result.first().chatImage)
        assertTrue(StudioOperation.EDIT in result.first().operations)
        assertFalse(result.last().chatImage)
    }

    @Test fun freeVariantsMustBeDedicatedAndExplicit() {
        val labelOnly = StudioModel(StudioRoute.OPENROUTER, "vendor/image:free", "Free", price = "Free", provider = "verified")
        assertFalse(labelOnly.verifiedFreeRouterImage)
        val prices = listOf(StudioImagePriceLine("output_image", "image", "0"))
        val free = labelOnly.copy(imagePricing = prices, imagePricingFingerprint = prices.imagePriceFingerprint())
        assertFalse(free.copy(unavailableReason = "Stale").verifiedFreeRouterImage)
        assertFalse(free.copy(imagePricingFingerprint = "").verifiedFreeRouterImage)
        assertFalse(free.copy(imagePricing = prices + StudioImagePriceLine("input_reference", "image", "1")).verifiedFreeRouterImage)
        assertTrue(free.verifiedFreeRouterImage)
        assertFalse(free.copy(chatImage = true).verifiedFreeRouterImage)
        assertFalse(free.copy(id = "vendor/image").verifiedFreeRouterImage)
        assertFalse(free.copy(price = "Usage-based").verifiedFreeRouterImage)
    }

    @Test fun chatImagesCarryPrivacyAndParseInlineResult() {
        val model = StudioModel(StudioRoute.OPENROUTER, "vendor/chat", "Chat", chatImage = true)
        val request = StudioRequest(model, "Draw a tree")
        val policy = StudioRouterPolicy(OpenRouterProviderRouting(zdr = true), null)
        val payload = routerChatImagePayload(request, policy, emptyList())
        assertTrue(payload.objectAt("provider").flagAt("zdr"))
        assertEquals(listOf("text", "image"), payload.stringsAt("modalities"))
        val response = studioDocument(
            """{"model":"vendor/chat","choices":[{"message":{"images":[{"image_url":{"url":"data:image/png;base64,AQID"}}]}}]}"""
        )
        assertEquals(listOf<Byte>(1, 2, 3), routerChatImageOutput(response, request).bytes.toList())
    }

    @Test fun pricesCompareOnlyKnownOutputImageRates() {
        val image = StudioModel(StudioRoute.OPENROUTER, "vendor/a", "A", price = "From US$0.05/image")
        val token = image.copy(id = "vendor/b", price = "From US$0.000001/token")
        val expensive = image.copy(id = "vendor/c", price = "From US$0.12/image")
        val prices = listOf(StudioImagePriceLine("output_image", "image", "0"))
        val free = image.copy(id = "vendor/d:free", price = "Free", provider = "verified", imagePricing = prices, imagePricingFingerprint = prices.imagePriceFingerprint())
        val models = listOf(token, expensive, image, free)
        assertEquals(listOf(free, image, expensive, token), models.sortImagePicker("Image price", emptyList()))
        assertEquals(token, models.sortImagePicker("Recent", listOf(token.pickerIdentity)).first())
    }

    @Test fun cachedModelsAreNeverExecutableAndExpire() {
        val model = StudioModel(StudioRoute.OPENROUTER, "vendor/image", "Image")
        val now = 1_000_000_000L
        val snapshot = StudioImageCatalogCache.Snapshot(now - 1000, listOf(model))
        val cached = StudioImageCatalogCache.staleModels(snapshot, now).single()
        assertTrue(cached.unavailableReason.isNotBlank())
        assertTrue(StudioImageCatalogCache.staleModels(snapshot, now + 8 * 24 * 60 * 60 * 1000L).isEmpty())
        assertTrue(StudioImageCatalogCache.staleModels(snapshot.copy(observedAt = now + 1), now).isEmpty())
        assertTrue(StudioImageCatalogCache.staleModels(snapshot.copy(models = listOf(model.copy(route = StudioRoute.DEVICE))), now).isEmpty())
    }

    @Test fun suffixAloneAndPartialPricingDoNotProveFreeGeneration() {
        val summary = studioDocument("""{"id":"vendor/image:free"}""")
        val free = studioDocument(
            """{"provider_tag":"verified","pricing":[{"billable":"output_image","unit":"image","cost_usd":0}]}"""
        )
        val paid = studioDocument(
            """{"provider_tag":"verified","pricing":[{"billable":"output_image","unit":"image","cost_usd":0},{"billable":"input_reference","unit":"image","cost_usd":0.01}]}"""
        )
        assertFalse(checkNotNull(routerImageModel(summary, "profile")).verifiedFreeRouterImage)
        assertFalse(checkNotNull(routerImageModel(summary, "profile", paid)).verifiedFreeRouterImage)
        assertTrue(checkNotNull(routerImageModel(summary, "profile", free)).verifiedFreeRouterImage)
    }

    @Test fun recommendationUsesCapabilitiesAndNeverUnavailableModels() {
        val basic = StudioModel(StudioRoute.OPENROUTER, "vendor/basic", "Basic", supportsStream = true, resolutions = listOf("1K"))
        val detailed = basic.copy(id = "vendor/detail", supportsStream = false, resolutions = listOf("1K", "4K"))
        val blocked = detailed.copy(id = "vendor/blocked", resolutions = listOf("8K"), unavailableReason = "Refresh")
        val choices = listOf(basic, detailed, blocked)
        assertEquals(basic, choices.recommendImageModel(StudioQuality.INSTANT))
        assertEquals(detailed, choices.recommendImageModel(StudioQuality.ULTRA))
        assertEquals(null, listOf(blocked).recommendImageModel(StudioQuality.PRO))
    }

    @Test fun outputEstimateDoesNotMixTokenRatesOrAuthorizeUnavailableModels() {
        val model = StudioModel(StudioRoute.OPENROUTER, "vendor/image", "Image", maxCount = 4, price = "From US$0.05/image")
        assertEquals("0.15", model.imageOutputLowerBound(3)?.toPlainString())
        assertEquals(null, model.imageOutputLowerBound(5))
        assertEquals(null, model.copy(price = "From US$0.01/token").imageOutputLowerBound(1))
        assertEquals(null, model.copy(unavailableReason = "Refresh").imageOutputLowerBound(1))
    }

    @Test fun fastRecommendationRequiresComparableObservedSpeeds() {
        val streaming = StudioModel(StudioRoute.OPENROUTER, "vendor/stream", "Stream", supportsStream = true)
        val fast = streaming.copy(id = "vendor/fast", supportsStream = false)
        val unavailable = fast.copy(id = "vendor/offline", unavailableReason = "Refresh")
        val models = listOf(streaming, fast, unavailable)
        val observed = mapOf(
            streaming.key to StudioImagePerformance(3, 30_000),
            fast.key to StudioImagePerformance(4, 10_000),
            unavailable.key to StudioImagePerformance(5, 500)
        )
        assertEquals(fast, models.recommendImageModel(StudioQuality.FAST, observed))
        assertEquals(
            streaming,
            models.recommendImageModel(
                StudioQuality.INSTANT,
                mapOf(fast.key to StudioImagePerformance(1, 100))
            )
        )
    }

    @Test fun pinnedModelIdsPreserveProviderTagsAndRejectInvalidKeys() {
        assertEquals("vendor/custom", pinnedRouterModelId("OPENROUTER/profile/host/public/vendor/custom"))
        assertEquals("vendor/custom:free", pinnedRouterModelId("OPENROUTER/profile//vendor/custom:free"))
        assertEquals(null, pinnedRouterModelId("GEMINI/profile//vendor/custom"))
        assertEquals(null, pinnedRouterModelId("OPENROUTER//host/vendor/custom"))
        assertEquals(null, pinnedRouterModelId("OPENROUTER/profile/host/vendor/.."))
        assertEquals(null, pinnedRouterModelId("OPENROUTER/profile"))
    }
}
