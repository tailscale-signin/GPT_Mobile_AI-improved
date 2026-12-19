package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelState
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStatus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PortugueseReplayModelAvailabilityTest {
    private val ready = LocalVoiceModelState(LocalVoiceModelStatus.READY)
    private val missing = LocalVoiceModelState(LocalVoiceModelStatus.NOT_INSTALLED)

    @Test fun missingEnhancedSelectionDoesNotHideReplayOfAnInstalledLegacyVoice() {
        val models = mapOf("portuguese-m1" to ready, "portuguese-f07" to missing)
        assertTrue(portugueseReplayPackAvailable(models, missing))
    }

    @Test fun missingLegacySelectionDoesNotHideReplayOfAnInstalledEnhancedVoice() {
        val models = mapOf("portuguese-m1" to missing, "portuguese-f07" to ready)
        assertTrue(portugueseReplayPackAvailable(models, missing))
    }

    @Test fun noVerifiedPackCannotOfferReplayEvenWithStaleSelectedReadyState() {
        for (status in LocalVoiceModelStatus.entries.filter { it != LocalVoiceModelStatus.READY }) {
            val models = mapOf("portuguese-m1" to LocalVoiceModelState(status), "portuguese-f07" to missing)
            assertFalse(portugueseReplayPackAvailable(models, ready))
        }
    }

    @Test fun unknownVoiceCannotQualifyPortugueseReplay() {
        assertFalse(portugueseReplayPackAvailable(mapOf("unrecognized-voice" to ready), ready))
    }

    @Test fun originalSinglePackStateRemainsSupportedUntilPerVoiceInventoryArrives() {
        assertTrue(portugueseReplayPackAvailable(emptyMap(), ready))
        assertFalse(portugueseReplayPackAvailable(emptyMap(), missing))
        assertFalse(portugueseReplayPackAvailable(emptyMap(), null))
    }
}
