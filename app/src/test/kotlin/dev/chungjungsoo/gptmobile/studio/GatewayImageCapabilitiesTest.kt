package dev.chungjungsoo.gptmobile.studio

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayImageCapabilitiesTest {
    private fun model(fields: String) = gatewayImageModels(
        Json.parseToJsonElement("""{"schemaVersion":1,"models":[$fields]}""").jsonObject,
        "pc"
    ).single()

    @Test fun flux3UsesExactVariantCapabilitiesAndTheGatewaySampler() {
        val distilled = model(
            """{"id":"flux3/klein.safetensors","family":"flux3","variant":"distilled","maxSize":1536,"maxReferences":1}"""
        )
        assertTrue(StudioOperation.EDIT in distilled.operations)
        assertFalse(distilled.supportsGuidance)
        assertFalse(distilled.supportsMask)
        assertEquals(16, distilled.dimensionMultiple)
        val request = StudioRequest(distilled, "A mountain")
        val payload = gatewayImagePayload(request, "request-1234", StudioInputs())
        assertEquals(distilled.id, payload.textAt("model"))
        assertFalse("guidance" in payload || "steps" in payload)
        assertTrue(runCatching { request.copy(guidance = 3.5f).validateStudioOptions() }.isFailure)
        val base = model("""{"id":"flux3/base.safetensors","family":"flux3","variant":"base"}""")
        assertTrue(base.supportsGuidance)
        assertEquals("3.5", gatewayImagePayload(request.copy(model = base, guidance = 3.5f), "request-5678", StudioInputs()).textAt("guidance"))
    }

    @Test fun unspecifiedGatewaySamplingUsesThePcsDefaultsAtEveryQuality() {
        for (family in listOf("checkpoint", "flux1", "flux2", "zimage", "qwen", "qwen-edit", "ming")) {
            val renderer = StudioModel(StudioRoute.GATEWAY, "local", "Local", family = family, supportsSteps = true)
            for (quality in StudioQuality.entries) {
                assertNull("$family / $quality", renderer.renderSteps(null, quality))
                assertEquals(7, renderer.renderSteps(7, quality))
            }
        }
        val device = StudioModel(StudioRoute.DEVICE, "sd", "SD", supportsSteps = true)
        assertEquals(listOf(8, 14, 20, 30, 40, 50), StudioQuality.entries.map { device.renderSteps(null, it) })
        assertEquals(4, device.copy(family = "flux2").renderSteps(null, StudioQuality.ULTRA))
    }

    @Test fun aSmallDeclaredSizeHasAUsableDefaultAndEnforcesItsCustomLimit() {
        val renderer = model("""{"id":"checkpoint/compact.safetensors","family":"checkpoint","maxSize":384}""")
        assertEquals(listOf("384"), renderer.resolutions)
        assertTrue(renderer.supportsSize)
        val request = StudioRequest(renderer, "A quiet lake")
        assertEquals(384 to 384, request.dimensions())
        assertEquals(384 to 384, request.copy(resolution = renderer.resolutions.single()).dimensions())
        assertEquals(256 to 384, request.copy(resolution = "256x384").dimensions())
        assertTrue(runCatching { request.copy(resolution = "512x384").dimensions() }.isFailure)
        assertTrue(runCatching { request.copy(resolution = "768").dimensions() }.isFailure)
    }

    @Test fun mingOffers2048OnlyWhenTheGatewayAdvertisesIt() {
        val renderer = model("""{"id":"ming/design.safetensors","family":"ming","maxSize":2048}""")
        assertTrue("2K" in renderer.resolutions)
        assertEquals(2048 to 2048, StudioRequest(renderer, "A poster", resolution = "2K").dimensions())
        assertEquals(2048 to 1024, StudioRequest(renderer, "A poster", resolution = "2048x1024").dimensions())
        val restricted = model("""{"id":"ming/small.safetensors","family":"ming","maxSize":1024}""")
        assertFalse("2K" in restricted.resolutions)
        assertTrue(runCatching { StudioRequest(restricted, "A poster", resolution = "2048x1024").dimensions() }.isFailure)
        val legacy = model("""{"id":"ming/legacy.safetensors","family":"ming"}""")
        assertFalse("2K" in legacy.resolutions)
    }

    @Test fun declaredLimitsAndLatentGridsCannotBeExceededByPresetOrCustomDimensions() {
        val renderer = model("""{"id":"flux2/small.safetensors","family":"flux2","maxSize":768}""")
        val request = StudioRequest(renderer, "A garden")
        assertEquals(768 to 768, request.dimensions())
        assertTrue(runCatching { request.copy(resolution = "1024x768").dimensions() }.isFailure)
        assertTrue(runCatching { request.copy(resolution = "520x512").dimensions() }.isFailure)
        assertEquals(512 to 768, request.copy(resolution = "512x768").dimensions())
        val invalid = gatewayImageModels(Json.parseToJsonElement("""{"schemaVersion":1,"models":[{"id":"bad","family":"checkpoint","maxSize":1}]}""").jsonObject, "pc")
        assertTrue(invalid.isEmpty())
    }

    @Test fun editingWithoutMaskSupportNeverAdvertisesAreaOrExpansionOperations() {
        val renderer = model("""{"id":"flux2/edit.safetensors","family":"flux2","maxReferences":3,"mask":false}""")
        assertTrue(StudioOperation.EDIT in renderer.operations)
        assertTrue(StudioOperation.VARIATION in renderer.operations)
        assertFalse(StudioOperation.INPAINT in renderer.operations)
        assertFalse(StudioOperation.EXPAND in renderer.operations)
        val masked = model("""{"id":"checkpoint/edit.safetensors","family":"checkpoint","maxReferences":1,"mask":true}""")
        assertTrue(StudioOperation.INPAINT in masked.operations)
        assertTrue(StudioOperation.EXPAND in masked.operations)
    }

    @Test fun payloadRejectsAnUnsupportedMaskInsteadOfDroppingIt() {
        val renderer = model("""{"id":"flux2/edit.safetensors","family":"flux2","maxReferences":1,"mask":false}""")
        val request = StudioRequest(renderer, "Replace the selected area", StudioOperation.EDIT, references = listOf("reference"))
        assertTrue(runCatching { gatewayImagePayload(request, "request-1234", StudioInputs(listOf("photo"), "mask")) }.isFailure)
    }

    @Test fun payloadRequiresThePreparedMaskForAnExplicitAreaSelection() {
        val renderer = model("""{"id":"checkpoint/edit.safetensors","family":"checkpoint","maxReferences":1,"mask":true}""")
        val request = StudioRequest(renderer, "Replace the selected area", StudioOperation.INPAINT, listOf("reference"), mask = "selection")
        assertTrue(runCatching { gatewayImagePayload(request, "request-1234", StudioInputs(listOf("photo"))) }.isFailure)
        val payload = gatewayImagePayload(request, "request-1234", StudioInputs(listOf("photo"), "mask"))
        assertEquals("mask", payload.textAt("mask"))
    }

    @Test fun persistedAreaEditCapabilitiesAreRejectedIfTheModelHasNoNativeMask() {
        val legacy = StudioModel(
            StudioRoute.GATEWAY,
            "local",
            "Local",
            operations = listOf(StudioOperation.INPAINT, StudioOperation.EXPAND),
            maxReferences = 1,
            supportsMask = false
        )
        for (operation in legacy.operations) {
            val request = StudioRequest(legacy, "Extend the landscape", operation, listOf("reference"), mask = "selection".takeIf { operation == StudioOperation.INPAINT })
            assertTrue(runCatching { request.validateStudioOptions() }.isFailure)
            assertTrue(runCatching { StudioPolicy.validate(request, privateMode = false) }.isFailure)
        }
    }

    @Test fun explicitSamplingRespectsTheAdvertisedRangeWithoutChangingLegacyDefaults() {
        val turbo = model("""{"id":"checkpoint/turbo.safetensors","family":"checkpoint","maxSteps":10}""")
        val request = StudioRequest(turbo, "A mountain")
        for (steps in listOf(1, 4, 10)) request.copy(steps = steps).validateStudioOptions()
        for (steps in listOf(0, 11, 50)) assertTrue(runCatching { request.copy(steps = steps).validateStudioOptions() }.isFailure)
        val legacy = model("""{"id":"checkpoint/legacy.safetensors","family":"checkpoint"}""")
        request.copy(model = legacy, steps = 50).validateStudioOptions()
    }

    @Test fun onlyAnExplicitGatewayCapabilityAddsTheIdleReleaseCommand() {
        val renderer = model("""{"id":"checkpoint/sun.safetensors","family":"checkpoint"}""")
        val body = gatewayImagePayload(StudioRequest(renderer, "A sunrise"), "request-1234", StudioInputs())
        for (legacy in listOf("{}", """{"supportsIdleModelSwitch":false}""", """{"supportsIdleModelSwitch":"true"}""")) {
            assertEquals(body, body.withGatewayModelSwitch(Json.parseToJsonElement(legacy).jsonObject))
        }
        val command = body.withGatewayModelSwitch(Json.parseToJsonElement("""{"supportsIdleModelSwitch":true}""").jsonObject)
        assertTrue(command.flagAt("unloadIdle"))
        assertEquals(body, command - "unloadIdle")
    }

    @Test fun gatewayPayloadPreservesExplicitTuningAndOmitsUnspecifiedTuning() {
        val renderer = model("""{"id":"checkpoint/turbo.safetensors","family":"checkpoint","maxSize":512}""")
        val request = StudioRequest(renderer, "A mountain", steps = renderer.renderSteps(null, StudioQuality.ULTRA))
        val defaults = gatewayImagePayload(request, "request-1234", StudioInputs())
        assertFalse("steps" in defaults)
        assertFalse("guidance" in defaults)
        assertEquals(512, defaults.intAt("width"))
        val custom = gatewayImagePayload(request.copy(steps = 6, guidance = 2f), "request-5678", StudioInputs())
        assertEquals(6, custom.intAt("steps"))
        assertEquals("2.0", custom.textAt("guidance"))
    }
}
