package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelState
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStatus
import dev.chungjungsoo.gptmobile.data.voice.PocketPortugal
import dev.chungjungsoo.gptmobile.data.voice.VoiceInstallPlan
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionCompute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSetupPresentationTest {
    private val installed = LocalVoiceModelState(LocalVoiceModelStatus.READY)
    private val missing = LocalVoiceModelState(LocalVoiceModelStatus.NOT_INSTALLED)

    @Test fun theEnglishAndMultiCardsAdvertiseTheirActualSpokenLocales() {
        assertEquals(listOf("en-US"), VoiceSetupPreset.ENGLISH.plan().spokenLanguages().map { it.tag })
        assertEquals(listOf("en-US", "fr-FR", "de-DE", "es-ES", "it-IT", "pt-BR", "pt-PT", "nl-NL"), VoiceSetupPreset.MULTILINGUAL.plan().spokenLanguages().map { it.tag })
        assertNotEquals(voiceLanguageFlag("pt-BR"), voiceLanguageFlag("pt-PT"))
        assertEquals("", voiceLanguageFlag("pt"))
    }

    @Test fun recognitionSupportCannotBeMistakenForSpokenLanguageSupport() {
        val english = VoiceSetupPreset.ENGLISH.plan()
        assertEquals(28, english.recognition.model.supportedLanguages.size)
        assertEquals(1, english.spokenLanguages().size)
    }

    @Test fun everyAcceptedMultilingualPackContributesToCountAndDownloadTotal() {
        val plan = VoiceSetupPreset.MULTILINGUAL.plan()
        val progress = plan.progress(installed, installed, installed, missing)
        assertEquals(4, progress.packs.size)
        assertEquals(3, progress.readyCount)
        assertEquals(plan.downloadBytes, progress.totalBytes)
        assertEquals(plan.downloadBytes - PocketPortugal.downloadBytes, progress.receivedBytes)
        assertFalse(progress.ready)
        assertEquals("portugal", progress.packs.single { !it.ready }.id)
    }

    @Test fun missingOrFailedPortugalCannotBecomeReadyWhenOtherPacksAreReady() {
        val plan = VoiceSetupPreset.MULTILINGUAL.plan()
        assertTrue(plan.progress(installed, installed, installed, null).checking)
        assertFalse(plan.progress(installed, installed, installed, null).ready)
        val failed = LocalVoiceModelState(LocalVoiceModelStatus.FAILED, message = "Portugal download interrupted")
        assertEquals("Portugal download interrupted", plan.progress(installed, installed, installed, failed).error)
        assertFalse(plan.progress(installed, installed, installed, failed).ready)
        assertTrue(plan.progress(installed, installed, installed, installed).ready)
    }

    @Test fun aggregateBytesAreCatalogBoundedDuringDownloadsAndVerification() {
        val plan = VoiceSetupPreset.MULTILINGUAL.plan(VoiceRecognitionCompute.NPU)
        val transferring = LocalVoiceModelState(LocalVoiceModelStatus.DOWNLOADING, 53, Long.MAX_VALUE)
        val progress = plan.progress(installed, installed, installed, transferring)
        assertEquals(plan.downloadBytes, progress.totalBytes)
        assertEquals(plan.downloadBytes - PocketPortugal.downloadBytes + 53, progress.receivedBytes)
        assertEquals("portugal", progress.active?.id)
        assertFalse(progress.ready)
        assertEquals(plan.downloadBytes, plan.progress(installed, installed, installed, transferring.copy(downloadedBytes = Long.MAX_VALUE)).receivedBytes)
    }

    @Test fun legacyPlansNeitherAddPortugalNorRequireUnselectedAlignment() {
        val current = VoiceSetupPreset.MULTILINGUAL.plan()
        val old = current.copy(install = current.install.copy(portugal = false, forcedAlignment = false))
        val progress = old.progress(installed, installed, missing, missing)
        assertEquals(2, progress.packs.size)
        assertTrue(progress.ready)
        assertFalse(old.spokenLanguages().any { it.tag == "pt-PT" })
        assertEquals(old.downloadBytes, progress.totalBytes)
        assertEquals(old.install, VoiceInstallPlan.restore(old.install.identity))
    }

    @Test fun continuingAfterAProcessorChangeRequiresAReviewedChoice() {
        val shown = VoiceSetupPreset.ENGLISH.plan(VoiceRecognitionCompute.CPU)
        val choice = VoiceSetupChoice(shown.preset, shown.install.identity)
        assertEquals(shown, choice.resolve(mapOf(shown.preset to shown)))
        assertNull(choice.resolve(null))
        assertNull(choice.resolve(mapOf(shown.preset to shown.preset.plan(VoiceRecognitionCompute.NPU))))
    }
}
