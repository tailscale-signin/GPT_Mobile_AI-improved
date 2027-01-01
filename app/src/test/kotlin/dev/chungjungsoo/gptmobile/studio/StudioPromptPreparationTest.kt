package dev.chungjungsoo.gptmobile.studio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioPromptPreparationTest {
    private val model = StudioModel(
        StudioRoute.OPENROUTER,
        "vendor/image",
        "Image",
        operations = listOf(StudioOperation.CREATE, StudioOperation.EDIT),
        maxReferences = 1,
        maxCount = 4
    )

    @Test fun premiumModesPreserveUserPromptAndNeverIncreaseRequestedCount() {
        val prompt = "A red umbrella in snow. No people."
        val original = StudioRequest(model, prompt, count = 1)
        val balanced = StudioPolicy.prepare(original)
        val pro = StudioPolicy.prepare(original.copy(quality = StudioQuality.PRO))
        val ultra = StudioPolicy.prepare(original.copy(quality = StudioQuality.ULTRA))
        assertEquals(prompt, balanced.prompt)
        assertTrue(pro.prompt.startsWith(prompt))
        assertTrue(ultra.prompt.startsWith(pro.prompt))
        assertTrue(ultra.prompt.length > pro.prompt.length)
        assertEquals(1, pro.count)
        assertEquals(1, ultra.count)
        assertEquals(model, ultra.model)
        assertEquals(3, StudioPolicy.prepare(original.copy(quality = StudioQuality.ULTRA, count = 3)).count)
    }

    @Test fun refinementIsBoundedAndRetainsTheEntireOriginalDescription() {
        val local = model.copy(route = StudioRoute.DEVICE, id = "device-sd")
        val prompt = "x".repeat(1990)
        val prepared = StudioPolicy.prepare(StudioRequest(local, prompt, quality = StudioQuality.ULTRA))
        assertEquals(prompt, prepared.prompt)
        assertTrue(prepared.prompt.length <= StudioPromptPreparation.limit(local))
    }

    @Test fun editingAddsFidelityInstructionsWithoutChangingInputs() {
        val request = StudioRequest(
            model,
            "Change the umbrella to blue.",
            StudioOperation.EDIT,
            references = listOf("reference"),
            quality = StudioQuality.ULTRA
        )
        val prepared = StudioPolicy.prepare(request)
        assertTrue(prepared.prompt.contains(request.prompt))
        assertTrue(prepared.prompt.contains("preserve unaffected content"))
        assertEquals(request.references, prepared.references)
        assertEquals(request.operation, prepared.operation)
    }

    @Test fun deterministicPhotoToolsDoNotAdvertisePromptRefinement() {
        val tool = model.copy(route = StudioRoute.DEVICE, id = "device-tools")
        assertFalse(StudioPromptPreparation.supportsRefinement(tool))
    }
}
