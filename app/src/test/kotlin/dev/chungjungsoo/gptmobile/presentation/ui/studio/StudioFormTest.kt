package dev.chungjungsoo.gptmobile.presentation.ui.studio

import dev.chungjungsoo.gptmobile.studio.StudioImage
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioOperation
import dev.chungjungsoo.gptmobile.studio.StudioReceipt
import dev.chungjungsoo.gptmobile.studio.StudioRequest
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioFormTest {
    private val device = StudioModel(StudioRoute.DEVICE, "sd", "Stable Diffusion")
    private val gateway = device.copy(
        route = StudioRoute.GATEWAY, id = "flux", label = "FLUX", family = "flux2",
        operations = StudioOperation.entries.toList(), maxReferences = 2,
        ratios = listOf("1:1", "2:3"), resolutions = listOf("512", "1K"), supportsSize = true, supportsSeed = true, supportsMask = true
    )
    private val cloud = gateway.copy(route = StudioRoute.OPENROUTER, profileUid = "test")
    private val options = listOf(cloud, device, gateway)

    @Test
    fun referenceSelectionKeepsTheExactGatewayAndNeverFallsBack() {
        val other = gateway.copy(profileUid = "another-pc")
        val incompatible = listOf(
            gateway.copy(id = "upscale", operations = listOf(StudioOperation.UPSCALE)),
            gateway.copy(id = "edit", minReferences = 1),
            gateway.copy(id = "missing", unavailableReason = "Offline")
        )
        val choices = (options + other + other + incompatible).gatewayReferenceModels()
        assertEquals(listOf(gateway, other), choices)
        val review = StudioForm(prompt = "Lighthouse", route = cloud.route, key = cloud.key)
            .changeModel(other.route, other.key)
        assertEquals(other, review.select(review.available(choices, privateMode = false)))
        assertEquals("Lighthouse", review.prompt)
        assertNull(review.select(review.available(options, privateMode = false)))
        assertNull(review.select(review.available(choices, privateMode = true)))
    }

    @Test
    fun expansionNeedsVerifiedMaskTransportEvenBeforeTheLocalMaskIsCreated() {
        val form = StudioForm(operation = StudioOperation.EXPAND, references = listOf("photo"))
        assertTrue(form.requiresUnsupportedMask(cloud))
        assertTrue(form.requiresUnsupportedMask(cloud.copy(supportsMask = true)))
        assertEquals("Choose a model with native mask support.", form.problem(cloud))
        assertNull(form.problem(cloud.copy(supportsMask = true, maskTransport = "provider")))
        assertNull(form.problem(cloud.copy(supportsMask = true, maskTransport = "markup")))
        assertNull(form.problem(gateway))
        assertTrue(form.requiresUnsupportedMask(gateway.copy(supportsMask = false)))
        assertEquals("Choose a model with native mask support.", form.problem(gateway.copy(supportsMask = false)))
    }

    @Test
    fun gatewayCustomDimensionsAndSamplingFollowTheSelectedModelsLimits() {
        val compact = gateway.copy(maxSize = 384, maxSteps = 10, supportsSteps = true)
        val form = StudioForm(prompt = "Sky", custom = true, width = "384", height = "256", steps = "4")
        assertNull(form.problem(compact))
        assertNotNull(form.copy(width = "512").problem(compact))
        assertEquals("Choose 1–10 steps.", form.copy(steps = "11").problem(compact))
        assertEquals(listOf("Steps"), form.copy(steps = "20").switchRenderer(compact.route, compact.key).incompatibleSettings(compact))
        assertEquals("", form.copy(steps = "20").resetIncompatible(compact).steps)
        val ming = compact.copy(family = "ming", maxSize = 2048)
        assertNull(form.copy(width = "2048", height = "1024").problem(ming))
    }

    @Test
    fun rendererSwitchBlocksLossySubmissionUntilOnlyTheIncompatibleOptionsAreReset() {
        val draft = StudioForm(prompt = "Sky", ratio = "2:3", resolution = "4K", seed = "17", count = 3, steps = "20")
        val switched = draft.switchRenderer(gateway.route, gateway.key)
        assertEquals(listOf("Resolution", "Image count", "Steps"), switched.incompatibleSettings(gateway))
        assertTrue(runCatching { switched.request(gateway) }.isFailure)
        assertTrue(runCatching { draft.switchRenderer(null).request(gateway) }.isFailure)
        val accepted = switched.resetIncompatible(gateway)
        assertEquals(switched.copy(resolution = "", count = 1, steps = ""), accepted)
        assertEquals("2:3", accepted.request(gateway).ratio)
        assertEquals(17L, accepted.request(gateway).seed)
        assertEquals(accepted, accepted.resetIncompatible(gateway))
    }

    @Test
    fun reselectingAPinKeepsTheDraftButAutoRechecksTheResolvedModel() {
        val pinned = StudioRequest(gateway, "Sky", ratio = "2:3", seed = 17L).retryForm()
        assertEquals(pinned, pinned.switchRenderer(gateway.route, gateway.key))
        val automatic = pinned.switchRenderer(null)
        assertEquals(17L, automatic.request(gateway).seed)
        assertEquals(listOf("Aspect ratio", "Seed"), automatic.incompatibleSettings(device))
        assertTrue(runCatching { automatic.request(device) }.isFailure)
        assertEquals("Sky", automatic.resetIncompatible(device).request(device).prompt)
        assertEquals(17L, automatic.request(gateway).seed)
    }

    @Test
    fun automaticNeverFallsBackToCloudAndRespectsAPin() {
        val automatic = StudioForm(prompt = "Lamp on a desk")
        assertEquals(gateway, automatic.select(automatic.available(options, false)))
        assertEquals(device, automatic.select(automatic.available(options, true)))
        assertNull(automatic.select(automatic.available(listOf(cloud), false)))
        val selected = automatic.changeModel(StudioRoute.GATEWAY, gateway.key)
        assertNull(selected.select(selected.available(listOf(cloud, gateway.copy(profileUid = "changed")), false)))
        val online = automatic.changeModel(StudioRoute.OPENROUTER)
        assertTrue(online.available(options, true).isEmpty())
        assertEquals(cloud, online.select(online.available(options, false)))
    }

    @Test
    fun optionsDoNotLeakAcrossModelsOrIntoUnsupportedRequests() {
        val form = StudioForm(
            prompt = "Sky",
            ratio = "2:3",
            resolution = "1K",
            count = 3,
            negative = "clouds",
            seed = "3",
            steps = "20",
            guidance = "3"
        )
        assertEquals(StudioRequest(device, "Sky"), form.request(device))
        assertEquals(StudioRequest(device, "Sky"), form.changeModel(StudioRoute.DEVICE).request(device))
        assertEquals(3L, form.request(gateway).seed)
        assertNotNull(form.copy(seed = "2147483648").problem(gateway))
    }

    @Test
    fun savedOptionsAndOriginalRetriesNeverSilentlyDowngradeWhenAModelChanges() {
        val saved = StudioForm(prompt = "Sky", requireSupportedOptions = true)
        val options = listOf(
            saved.copy(ratio = "16:9"),
            saved.copy(resolution = "2K"),
            saved.copy(count = 2),
            saved.copy(seed = "22"),
            saved.copy(steps = "30"),
            saved.copy(guidance = "4"),
            saved.copy(negative = "blur"),
            saved.copy(custom = true, width = "768", height = "1024")
        )
        for (form in options) {
            assertNotNull(form.problem(device))
            assertTrue(runCatching { form.request(device) }.isFailure)
            assertNull(form.changeModel(StudioRoute.DEVICE).problem(device))
        }
        val pinned = StudioRequest(gateway, "Sky", ratio = "2:3").retryForm()
        assertNotNull(pinned.problem(gateway.copy(ratios = listOf("1:1"))))
        assertNotNull(pinned.problem(cloud))
        assertEquals("2:3", pinned.request(gateway).ratio)
    }

    @Test
    fun validateCustomSizeAndReferenceLimits() {
        val form = StudioForm(prompt = "Sky", custom = true, width = "768", height = "1024", ratio = "2:3")
        assertEquals("", form.request(gateway).ratio)
        assertEquals("768x1024", form.request(gateway).resolution)
        assertNotNull(form.copy(width = "776").problem(gateway))
        assertNotNull(form.copy(height = "1540").problem(gateway))
        assertNotNull(form.copy(references = listOf("a", "b", "c")).problem(gateway))
        assertNotNull(form.problem(gateway.copy(minReferences = 1)))
    }

    @Test
    fun rejectUnsupportedCloudDimensionsAndOverlengthFinalPrompts() {
        val form = StudioForm(prompt = "Lamp", custom = true, width = "776", height = "768")
        val router = cloud.copy(family = "openai")
        assertNotNull(form.problem(router))
        assertNotNull(form.copy(width = "4096").problem(router))
        assertNull(form.copy(width = "2048").problem(router))
        assertNotNull(StudioForm(prompt = "A".repeat(998), style = "Cinematic").problem(device.copy(route = StudioRoute.HORDE)))
        assertNull(StudioForm(prompt = "A".repeat(2000)).problem(device))
        assertNotNull(StudioForm(prompt = "A".repeat(2001)).problem(device))
    }

    @Test
    fun inpaintRequiresActiveBrushAndChangingFirstReferenceDropsIt() {
        val draft = StudioForm(operation = StudioOperation.INPAINT, prompt = "replace mug", parent = "image", references = listOf("ref", "other"))
        assertNotNull(draft.problem(gateway))
        val brushed = draft.copy(mask = "mask.png")
        assertEquals("mask.png", brushed.removeReference(1).request(gateway).mask)
        assertNull(brushed.removeReference(0).mask)
        assertNull(brushed.removeReference(0).parent)
        assertNull(brushed.copy(operation = StudioOperation.EDIT).request(gateway).mask)
    }

    private fun version(id: String, parent: String? = null) = StudioImage(
        id, 7, "$id.png",
        StudioRequest(gateway, "Light in winter", StudioOperation.EDIT, listOf("ref"), parentId = parent),
        StudioReceipt("flux", "ComfyUI"), 1024, 704, 300000, id.length.toLong()
    )

    @Test
    fun regenerateAndVariationUseDifferentSources() {
        val source = version("one")
        val redo = source.draft(null).request(gateway)
        assertEquals("Light in winter", redo.prompt)
        assertEquals(listOf("ref"), redo.references)
        assertEquals("one", redo.parentId)
        val variation = source.draft(StudioOperation.VARIATION).request(gateway)
        assertEquals(listOf("one.png"), variation.references)
        assertEquals(StudioOperation.VARIATION, variation.operation)
    }

    @Test
    fun libraryHandlesBranchesDeletedParentsAndCycles() {
        val root = version("a")
        val b = version("bb", root.id).copy(favourite = true, collection = "places")
        val c = version("ccc", root.id)
        val list = listOf(b, c, version("alt"))
        assertEquals(listOf(b, c), list.versionsOf(c))
        assertEquals(listOf(b), list.filteredImages("WINTER", true, "places"))
        assertEquals(emptyList<StudioImage>(), list.filteredImages("summer", false, null))
        val loop = root.copy(request = root.request.copy(parentId = b.id))
        assertEquals(listOf(loop, b, c), (list + loop).versionsOf(b))
    }
}
