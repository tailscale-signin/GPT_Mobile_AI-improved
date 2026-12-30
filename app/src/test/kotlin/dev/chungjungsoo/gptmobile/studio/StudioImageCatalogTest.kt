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
        val free = StudioModel(StudioRoute.OPENROUTER, "vendor/image:free", "Free", price = "Free")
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
        val free = image.copy(id = "vendor/d:free", price = "Free")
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
}
