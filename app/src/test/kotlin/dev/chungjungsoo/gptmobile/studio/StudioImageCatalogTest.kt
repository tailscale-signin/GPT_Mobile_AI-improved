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
}
