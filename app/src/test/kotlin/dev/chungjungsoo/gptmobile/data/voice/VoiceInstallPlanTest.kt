package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class VoiceInstallPlanTest {
    private val english = VoiceInstallPlan.models(VoiceRecognitionConfiguration(), MediaPipeSpeechEngine.POCKET)
    private val multilingual = VoiceInstallPlan.models(VoiceRecognitionConfiguration(VoiceRecognitionModel.NEMOTRON_3_5), MediaPipeSpeechEngine.POCKET_MULTILINGUAL)

    @Test fun chosenPairsRoundTripWithExactProcessorsAndNoNativeSpeechDownload() {
        for (plan in listOf(english, multilingual)) {
            assertEquals(plan, VoiceInstallPlan.restore(plan.identity))
            assertEquals(VoiceRecognitionCompute.CPU, plan.recognition.compute)
            assertNull(plan.nativeVariant)
            assertEquals(plan.recognition.downloadBytes + plan.streaming.downloadBytes, plan.downloadBytes)
            assertFalse(plan.identity.contains("KOKORO"))
        }
        assertEquals(VoiceRecognitionModel.MOONSHINE_TINY, english.recognitionModel)
        assertEquals(MediaPipeSpeechEngine.POCKET, english.streamingEngine)
        assertEquals(VoiceRecognitionModel.NEMOTRON_3_5, multilingual.recognitionModel)
        assertEquals(MediaPipeSpeechEngine.POCKET_MULTILINGUAL, multilingual.streamingEngine)
        assertNotEquals(english.identity, multilingual.identity)
    }

    @Test fun explicitLegacyBundleIncludesItsCapturedNativeVariant() {
        for (variant in KokoroModelVariant.entries) {
            val plan = VoiceInstallPlan.legacy(variant)
            assertEquals(plan, VoiceInstallPlan.restore(plan.identity))
            assertEquals(variant, plan.nativeVariant)
            assertEquals(english.downloadBytes + variant.downloadBytes, plan.downloadBytes)
            assertNotEquals(english.identity, plan.identity)
        }
    }

    @Test fun unsupportedMoonshineGpuCannotSilentlyTurnIntoCpu() {
        assertThrows(IllegalArgumentException::class.java) {
            VoiceInstallPlan.models(VoiceRecognitionConfiguration(compute = VoiceRecognitionCompute.GPU), MediaPipeSpeechEngine.POCKET)
        }
        assertNull(VoiceInstallPlan.restore(english.identity.replace("|CPU|", "|GPU|")))
    }

    @Test fun malformedOrChangedManifestNeverFallsBackToAnotherBundle() {
        for (value in listOf(null, "", "missing", english.identity + "|extra", english.identity.replaceFirst("1|", "2|"))) {
            assertNull(VoiceInstallPlan.restore(value))
        }
        for (field in 1..7) {
            val changed = english.identity.split('|').toMutableList().apply { this[field] = "unknown" }.joinToString("|")
            assertNull(VoiceInstallPlan.restore(changed))
        }
    }
}
