package dev.chungjungsoo.gptmobile.data.voice

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceRecognitionDefaultsTest {
    @Test fun freshAndMalformedModelsUseNemotronWhileKnownChoicesSurvive() {
        assertEquals(VoiceRecognitionModel.NEMOTRON_3_5, VoiceRecognitionConfiguration().model)
        assertEquals(VoiceRecognitionModel.NEMOTRON_3_5, VoiceRecognitionModel.fromSaved(null))
        assertEquals(VoiceRecognitionModel.NEMOTRON_3_5, VoiceRecognitionModel.fromSaved("removed-model"))
        for (model in VoiceRecognitionModel.entries) assertEquals(model, VoiceRecognitionModel.fromSaved(model.id))
    }

    @Test fun validLegacyComputeChoicesRemainExplicitAndMissingChoicesStayAutomatic() {
        for (compute in VoiceRecognitionCompute.entries) assertFalse(VoiceRecognitionDefaults.isAutomatic(compute.name, null))
        assertTrue(VoiceRecognitionDefaults.isAutomatic(null, null))
        assertTrue(VoiceRecognitionDefaults.isAutomatic("unknown", null))
        assertTrue(VoiceRecognitionDefaults.isAutomatic(VoiceRecognitionCompute.CPU.name, true))
        assertFalse(VoiceRecognitionDefaults.isAutomatic(null, false))
    }

    @Test fun unsupportedSocOrModelDoesNotProbeOrInspectInstalledPacks() {
        for (soc in listOf("SM8650", "SM8850", "SM87500", "Tensor G4", "")) {
            assertEquals(
                VoiceRecognitionCompute.CPU,
                VoiceRecognitionDefaults.compute(VoiceRecognitionModel.NEMOTRON_3_5, soc) { error("No runtime probe needed") }
            )
        }
        assertEquals(
            VoiceRecognitionCompute.CPU,
            VoiceRecognitionDefaults.compute(VoiceRecognitionModel.MOONSHINE_TINY, "SM8750") { error("No runtime probe needed") }
        )
    }

    @Test fun supportedDeviceSelectsNpuBeforeAnyModelInstallationWithoutRequiringACpuPack() {
        var probes = 0
        val compute = VoiceRecognitionDefaults.compute(
            VoiceRecognitionModel.NEMOTRON_3_5,
            "SM8750-AB",
            {
                probes++
                true
            }
        )
        assertEquals(VoiceRecognitionCompute.NPU, compute)
        assertEquals(1, probes)
    }

    @Test fun matchingSocRequiresSuccessfulRuntimePreparationBeforeSelectingNpu() {
        for (ready in listOf(false, true)) {
            var probes = 0
            val compute = VoiceRecognitionDefaults.compute(VoiceRecognitionModel.NEMOTRON_3_5, "sm8750", {
                probes++
                ready
            })
            assertEquals(if (ready) VoiceRecognitionCompute.NPU else VoiceRecognitionCompute.CPU, compute)
            assertEquals(1, probes)
        }
    }

    @Test fun unavailableRuntimeSelectsOnlyCpuBeforeCaptureStarts() {
        assertEquals(
            VoiceRecognitionCompute.CPU,
            VoiceRecognitionDefaults.compute(VoiceRecognitionModel.NEMOTRON_3_5, "SM8750") { throw IllegalStateException("library digest mismatch") }
        )
    }

    @Test fun cancelledPreparationDoesNotPublishAnotherComputeChoice() {
        val cancellation = CancellationException("navigation ended")
        val result = runCatching {
            VoiceRecognitionDefaults.compute(VoiceRecognitionModel.NEMOTRON_3_5, "SM8750") { throw cancellation }
        }
        assertTrue(result.exceptionOrNull() === cancellation)
    }
}
