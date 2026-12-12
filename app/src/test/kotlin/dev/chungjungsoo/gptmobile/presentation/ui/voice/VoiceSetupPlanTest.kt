package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionCompute
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionConfiguration
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionDefaults
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionModel
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionModelCatalog
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSetupPlanTest {
    @Test fun olderAcceptedPlansKeepTheirOriginalDownloadAndNewPlansBindPortugal() {
        val next = VoiceSetupPreset.MULTILINGUAL.plan().install
        val previous = next.copy(portugal = false)
        assertTrue(next.portugal)
        assertEquals(previous, dev.chungjungsoo.gptmobile.data.voice.VoiceInstallPlan.restore(previous.identity))
        assertEquals(next, dev.chungjungsoo.gptmobile.data.voice.VoiceInstallPlan.restore(next.identity))
        assertNull(dev.chungjungsoo.gptmobile.data.voice.VoiceInstallPlan.restore(next.identity.dropLast(1)))
    }

    @Test fun supportedDevicePlansOneNpuRecognitionPackBeforeAnyModelIsInstalled() {
        val compute = VoiceRecognitionDefaults.compute(VoiceRecognitionModel.DEFAULT, "SM8750-AB") { true }
        val recognition = requireNotNull(VoiceRecognitionModelCatalog.pack(VoiceRecognitionModel.DEFAULT, VoiceRecognitionCompute.NPU))
        for ((preset, expectedBytes) in listOf(VoiceSetupPreset.ENGLISH to 933_396_627L, VoiceSetupPreset.MULTILINGUAL to 1_677_047_825L)) {
            val plan = preset.plan(compute)
            assertEquals(VoiceRecognitionCompute.NPU, plan.recognition.compute)
            assertEquals(recognition, plan.install.recognition)
            assertEquals(expectedBytes, plan.downloadBytes)
            assertNull(plan.install.nativeVariant)
            assertEquals(
                if (preset == VoiceSetupPreset.ENGLISH) setOf("NEMOTRON", "POCKET", "POCKET_FORCED_ALIGNMENT") else setOf("NEMOTRON", "POCKET_MULTILINGUAL", "POCKET_PORTUGAL", "POCKET_FORCED_ALIGNMENT"),
                plan.install.packs
            )
            assertNotEquals(preset.plan(VoiceRecognitionCompute.CPU).install.identity, plan.install.identity)
        }
    }

    @Test fun unsupportedDeviceOrUnavailableRuntimePlansOnlyCpu() {
        val unsupported = VoiceRecognitionDefaults.compute(VoiceRecognitionModel.DEFAULT, "SM8650") { error("Unsupported devices must not probe QNN") }
        val unavailable = VoiceRecognitionDefaults.compute(VoiceRecognitionModel.DEFAULT, "SM8750") { false }
        for (compute in listOf(unsupported, unavailable)) {
            val plan = VoiceSetupPreset.ENGLISH.plan(compute)
            assertEquals(VoiceRecognitionCompute.CPU, plan.recognition.compute)
            assertEquals(1_173_167_193L, plan.downloadBytes)
            assertEquals(setOf("NEMOTRON", "POCKET", "POCKET_FORCED_ALIGNMENT"), plan.install.packs)
        }
    }

    @Test fun acceptedProcessorAndAlignmentScopeRoundTripWithoutReplanning() {
        for (compute in listOf(VoiceRecognitionCompute.CPU, VoiceRecognitionCompute.NPU)) {
            for (preset in VoiceSetupPreset.entries) {
                val plan = preset.plan(compute)
                val pending = plan.preferences(VoicePreferences(), UUID.randomUUID().toString())
                assertEquals(plan.install.identity, pending.setupInstallPlan)
                assertEquals(plan, VoiceSetupPlan.restore(pending))
                assertTrue(plan.matchesRecognition(pending.recognitionConfiguration))
                assertEquals(plan.downloadBytes, VoiceSetupPlan.restore(pending)?.downloadBytes)
            }
        }
    }

    @Test fun removingOptionalAlignmentKeepsTheSelectedNpuRecognitionRoute() {
        val aligned = VoiceSetupPreset.MULTILINGUAL.plan(VoiceRecognitionCompute.NPU)
        val without = aligned.withForcedAlignment(false)
        assertEquals(VoiceRecognitionCompute.NPU, without.recognition.compute)
        assertEquals(aligned.install.recognition, without.install.recognition)
        assertFalse(without.forcedAlignment)
        assertEquals(1_348_862_844L, without.downloadBytes)
        assertEquals(setOf("NEMOTRON", "POCKET_MULTILINGUAL", "POCKET_PORTUGAL"), without.install.packs)
        assertNotEquals(aligned.install.identity, without.install.identity)
        assertEquals(aligned, without.withForcedAlignment(true))
        val english = VoiceSetupPreset.ENGLISH.plan(VoiceRecognitionCompute.NPU)
        assertTrue(english.forcedAlignment)
        assertEquals(english, english.withForcedAlignment(false).withForcedAlignment(true))
    }

    @Test fun oldEnglishCpuJournalKeepsTinyInsteadOfAcquiringTheNewNemotronDefault() {
        val pending = VoiceSetupPreset.ENGLISH.preferences(VoicePreferences(), UUID.randomUUID().toString(), forcedAlignment = false).copy(
            recognitionModel = VoiceRecognitionModel.MOONSHINE_TINY,
            recognitionComputeAutomatic = false,
            setupInstallPlan = null
        )
        val restored = requireNotNull(VoiceSetupPlan.restore(pending))
        assertEquals(VoiceRecognitionModel.MOONSHINE_TINY, restored.recognition.model)
        assertEquals(VoiceRecognitionCompute.CPU, restored.recognition.compute)
        assertEquals(208_000_515L, restored.downloadBytes)
        assertFalse(restored.forcedAlignment)
        assertTrue(restored.matchesRecognition(pending.recognitionConfiguration))
        assertNotEquals(VoiceSetupPreset.ENGLISH.plan().install.identity, restored.install.identity)
    }

    @Test fun presentMalformedOrChangedPlanCannotBeReconstructedAsCpu() {
        val plan = VoiceSetupPreset.MULTILINGUAL.plan(VoiceRecognitionCompute.NPU)
        val pending = plan.preferences(VoicePreferences(), UUID.randomUUID().toString())
        val changedManifest = plan.install.identity.substringBeforeLast('|') + "|" + "0".repeat(64)
        for (identity in listOf("", "invalid", "x".repeat(513), changedManifest)) {
            assertNull(VoiceSetupPlan.restore(pending.copy(setupInstallPlan = identity)))
        }
        assertNull(VoiceSetupPlan.restore(pending.copy(setupInstallPlan = null)))
        assertNull(VoiceSetupPlan.restore(pending.copy(setupForcedAlignment = false)))
    }

    @Test fun malformedIdentityValuesRemainPresentAndInvalidThroughPreferenceReading() {
        assertNull(voiceSetupPlanIdentity(null))
        for (value in listOf(7, true, "x".repeat(513))) {
            val read = readVoicePreferences(
                mapOf(
                    "voice_setup_selection" to "ENGLISH",
                    "voice_setup_operation" to UUID.randomUUID().toString(),
                    "voice_setup_plan" to value,
                    "recognition_model" to "nemotron-3.5",
                    "recognition_compute" to "CPU"
                )
            )
            assertEquals("", read.setupInstallPlan)
            assertNull(VoiceSetupPlan.restore(read))
        }
    }

    @Test fun matchingAPlanRequiresItsExactProcessorEvenForAutomaticPreferences() {
        val npu = VoiceSetupPreset.ENGLISH.plan(VoiceRecognitionCompute.NPU)
        assertTrue(npu.matchesRecognition(npu.recognition))
        assertTrue(npu.matchesRecognition(npu.recognition.copy(automaticCompute = false)))
        assertFalse(npu.matchesRecognition(npu.recognition.copy(compute = VoiceRecognitionCompute.CPU)))
        assertFalse(npu.matchesRecognition(npu.recognition.copy(compute = VoiceRecognitionCompute.GPU)))
        assertFalse(npu.matchesRecognition(npu.recognition.copy(threads = 2)))
        assertFalse(npu.matchesRecognition(VoiceRecognitionConfiguration(VoiceRecognitionModel.MOONSHINE_TINY)))
    }
}
