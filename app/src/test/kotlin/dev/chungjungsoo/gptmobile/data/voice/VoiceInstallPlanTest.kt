package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceInstallPlanTest {
    private val english = VoiceInstallPlan.models(VoiceRecognitionConfiguration(VoiceRecognitionModel.MOONSHINE_TINY), MediaPipeSpeechEngine.POCKET)
    private val multilingual = VoiceInstallPlan.models(VoiceRecognitionConfiguration(VoiceRecognitionModel.NEMOTRON_3_5), MediaPipeSpeechEngine.POCKET_MULTILINGUAL)

    @Test fun historicalQueuedPlansRetainTheirExactIdentityAndBytes() {
        val oldEnglish = "1|MOONSHINE_TINY|CPU|POCKET|NONE|1611bfc71df47fa11f30bdcbd28d55ce8f759998676244ac64129c52cac0e809|465e0083cd61188772aed76160b07af0dcf59057497d7659f43f3f2b13a174a1|NONE"
        val oldMultilingual = "1|NEMOTRON_3_5|CPU|POCKET_MULTILINGUAL|NONE|4e33e083c2a6d294b8cfa2ad0e5a0427cc03102974e79a1b94312858aa1dbff2|9c5427cf3fe2d6680f8268e1c06537496be52d818ef12233a461bf193f314b3c|NONE"
        for ((identity, bytes) in listOf(oldEnglish to 208_000_515L, oldMultilingual to 1_442_277_316L)) {
            val restored = requireNotNull(VoiceInstallPlan.restore(identity))
            assertEquals(identity, restored.identity)
            assertEquals(bytes, restored.downloadBytes)
            assertFalse(restored.forcedAlignment)
            assertFalse("POCKET_FORCED_ALIGNMENT" in restored.packs)
        }
        assertEquals(oldEnglish, english.identity)
        assertEquals(oldMultilingual, multilingual.identity)
    }

    @Test fun newDefaultRecognitionPlanUsesNemotronWithoutRewritingExistingQueuedPlans() {
        val fresh = VoiceInstallPlan.models(VoiceRecognitionConfiguration(), MediaPipeSpeechEngine.POCKET)
        assertEquals(VoiceRecognitionModel.NEMOTRON_3_5, fresh.recognitionModel)
        assertEquals(VoiceRecognitionCompute.CPU, fresh.recognitionCompute)
        assertEquals(fresh, VoiceInstallPlan.restore(fresh.identity))
        assertEquals(VoiceRecognitionModel.MOONSHINE_TINY, VoiceInstallPlan.restore(english.identity)?.recognitionModel)
        assertNotEquals(english.identity, fresh.identity)
    }

    @Test fun newMultilingualPlanExplicitlyBindsTheThirdPackAndItsAdditionalBytes() {
        val aligned = VoiceInstallPlan.models(VoiceRecognitionConfiguration(VoiceRecognitionModel.NEMOTRON_3_5), MediaPipeSpeechEngine.POCKET_MULTILINGUAL, forcedAlignment = true)
        assertTrue(aligned.forcedAlignment)
        assertTrue(aligned.identity.startsWith("2|"))
        assertEquals(setOf("NEMOTRON", "POCKET_MULTILINGUAL", "POCKET_FORCED_ALIGNMENT"), aligned.packs)
        assertEquals(multilingual.downloadBytes + PocketForcedAlignmentModelStore.TOTAL_BYTES, aligned.downloadBytes)
        assertEquals(aligned, VoiceInstallPlan.restore(aligned.identity))
        assertNotEquals(multilingual.identity, aligned.identity)
        assertNull(VoiceInstallPlan.restore(aligned.identity.substringBeforeLast('|') + "|" + "0".repeat(64)))
        assertNull(VoiceInstallPlan.restore(aligned.identity.replaceFirst("2|", "1|")))
        assertThrows(IllegalArgumentException::class.java) { VoiceInstallPlan.legacy(KokoroModelVariant.INT8).copy(forcedAlignment = true) }
    }

    @Test fun englishPlanSharesTheAcousticPackWithoutChangingItsSpeechOrRecognitionPack() {
        val aligned = english.copy(forcedAlignment = true)
        assertEquals(english.recognition, aligned.recognition)
        assertEquals(english.streaming, aligned.streaming)
        assertEquals(english.downloadBytes + PocketForcedAlignmentModelStore.TOTAL_BYTES, aligned.downloadBytes)
        assertEquals(setOf("MOONSHINE", "POCKET", "POCKET_FORCED_ALIGNMENT"), aligned.packs)
        assertEquals(aligned, VoiceInstallPlan.restore(aligned.identity))
        assertEquals(english, VoiceInstallPlan.restore(english.identity))
        assertNotEquals(english.identity, aligned.identity)
        assertNull(VoiceInstallPlan.restore(aligned.identity.substringBeforeLast('|') + "|" + "0".repeat(64)))
    }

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
            VoiceInstallPlan.models(VoiceRecognitionConfiguration(VoiceRecognitionModel.MOONSHINE_TINY, VoiceRecognitionCompute.GPU), MediaPipeSpeechEngine.POCKET)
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
