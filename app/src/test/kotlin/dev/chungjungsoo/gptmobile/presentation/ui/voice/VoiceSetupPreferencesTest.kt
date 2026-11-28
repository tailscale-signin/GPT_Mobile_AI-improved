package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.app.Application
import android.app.job.JobScheduler
import android.content.Context
import android.content.SharedPreferences
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.work.WorkManager
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechCatalog
import dev.chungjungsoo.gptmobile.data.voice.VoicePluginInstall
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionCompute
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionModel
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionModelCatalog
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechBackend
import java.lang.reflect.Proxy
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class VoiceSetupPreferencesTest {
    private class FaultPreferences(private val delegate: SharedPreferences) : SharedPreferences by delegate {
        var commits = 0
        var failAt: Int? = null
        override fun edit(): SharedPreferences.Editor {
            val editor = delegate.edit()
            return Proxy.newProxyInstance(SharedPreferences.Editor::class.java.classLoader, arrayOf(SharedPreferences.Editor::class.java)) { proxy, method, args ->
                if (method.name == "commit" && ++commits == failAt) {
                    false
                } else {
                    val result = method.invoke(editor, *(args ?: emptyArray()))
                    if (result === editor) proxy else result
                }
            } as SharedPreferences.Editor
        }
    }

    private class Fixture(scope: TestScope) {
        private val context = RuntimeEnvironment.getApplication()
        val voiceDisk = FaultPreferences(context.getSharedPreferences("setup-voice-${UUID.randomUUID()}", Context.MODE_PRIVATE))
        val backendDisk = FaultPreferences(context.getSharedPreferences("setup-backend-${UUID.randomUUID()}", Context.MODE_PRIVATE))
        val voice = VoicePreferenceStore({ voiceDisk }, scope.backgroundScope)
        val backend = VoiceBackendPreferenceStore({ backendDisk }, scope.backgroundScope)
        val downloads = mutableListOf<VoiceSetupPreset>()
        val coordinator = VoiceSetupCoordinator(voice, backend) { preset ->
            // Downloads cannot begin from optimistic, partially saved configurations.
            val saved = readVoicePreferences(voiceDisk.all)
            assertEquals(preset.selection, saved.setupSelection)
            assertNull(saved.setupOperationId)
            assertEquals(preset.recognition, saved.recognitionConfiguration)
            assertEquals(preset.speechBackend.name, backendDisk.getString("backend", null))
            downloads += preset
        }
    }

    @Test fun firstRunRequiresChoiceAndLegacySettingsArePreservedWithoutSelectingAPreset() {
        assertEquals(VoiceSetupSelection.REQUIRED, readVoicePreferences(emptyMap<String, Any>()).setupSelection)
        assertEquals(VoiceSetupSelection.EXISTING, readVoicePreferences(emptyMap<String, Any>(), hasSavedBackend = true).setupSelection)
        val legacy = readVoicePreferences(mapOf("language" to "fr-CA", "recognition_model" to "zipformer-fr", "captions" to false))
        assertEquals(VoiceSetupSelection.EXISTING, legacy.setupSelection)
        assertEquals("fr-CA", legacy.language)
        assertEquals(VoiceRecognitionModel.ZIPFORMER_FR, legacy.recognitionModel)
        assertFalse(legacy.captions)
        assertNull(legacy.setupOperationId)
    }

    @Test fun genericAutosaveKeepsAnUnresolvedChoiceAcrossRecreation() = runTest {
        val f = Fixture(this)
        runCurrent()
        val initial = requireNotNull(f.voice.preferences.value)
        f.voice.save(initial.copy(captions = false))
        runCurrent()
        val restored = VoicePreferenceStore({ f.voiceDisk }, backgroundScope, hasSavedBackend = { true })
        runCurrent()
        assertEquals(VoiceSetupSelection.REQUIRED, restored.preferences.value?.setupSelection)
        assertFalse(requireNotNull(restored.preferences.value).captions)
        assertTrue(f.downloads.isEmpty())
    }

    @Test fun anUnavailableBackendMigrationProbeCannotDiscardSavedVoiceSettings() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val disk = context.getSharedPreferences("setup-migration-${UUID.randomUUID()}", Context.MODE_PRIVATE)
        disk.edit().putString("language", "fr-CA").putBoolean("captions", false).commit()
        val store = VoicePreferenceStore({ disk }, backgroundScope, hasSavedBackend = { error("backend file unavailable") })
        runCurrent()
        val saved = requireNotNull(store.preferences.value)
        assertEquals("fr-CA", saved.language)
        assertFalse(saved.captions)
        assertEquals(VoiceSetupSelection.EXISTING, saved.setupSelection)
        assertNull(store.saveError.value)
    }

    @Test fun bothPresetsPersistExactSupportedModelsBeforeRequestingTheirTwoDownloads() = runTest {
        for (preset in VoiceSetupPreset.entries) {
            val f = Fixture(this)
            runCurrent()
            assertTrue(f.coordinator.select(preset))
            val selected = requireNotNull(f.voice.preferences.value)
            assertEquals(preset.selection, selected.setupSelection)
            assertEquals(preset.recognition, selected.recognitionConfiguration)
            assertEquals(preset.speechBackend, f.backend.state.value?.value?.backend)
            assertEquals(listOf(preset), f.downloads)
            assertEquals(preset, f.coordinator.target.value)
            assertNull(selected.setupOperationId)
            assertFalse(f.voiceDisk.contains("voice_setup_operation"))
            assertEquals(VoiceRecognitionCompute.CPU, preset.recognition.compute)
            val pack = requireNotNull(VoiceRecognitionModelCatalog.pack(preset.recognition.model, preset.recognition.compute))
            assertEquals(pack.downloadBytes + MediaPipeSpeechCatalog.model(preset.engine).downloadBytes, preset.downloadBytes)
        }
        assertNull(VoiceRecognitionModelCatalog.pack(VoiceRecognitionModel.MOONSHINE_TINY, VoiceRecognitionCompute.GPU))
    }

    @Test fun multilingualKeepsSupportedRecognitionLocalesAndSelectsAvailableSpeechVoices() = runTest {
        for ((input, expectedRecognition, expectedVoice) in listOf(
            Triple("fr-CA", "fr-CA", "estelle"),
            Triple("de-DE", "de-DE", "juergen"),
            Triple("ja-JP", "ja-JP", "azelma"),
            Triple("zz-ZZ", "en-US", "azelma")
        )) {
            val f = Fixture(this)
            runCurrent()
            f.voice.save(requireNotNull(f.voice.preferences.value).copy(language = input, translationMode = true, spokenReplies = false))
            runCurrent()
            assertTrue(f.coordinator.select(VoiceSetupPreset.MULTILINGUAL))
            val selected = requireNotNull(f.voice.preferences.value)
            assertEquals(expectedRecognition, selected.language)
            assertFalse(selected.translationMode)
            assertTrue(selected.spokenReplies)
            assertEquals(expectedVoice, f.backend.state.value?.value?.streamingVoice(VoiceSetupPreset.MULTILINGUAL.engine))
            if (input == "ja-JP") assertEquals("en-US", VoiceSetupPreset.MULTILINGUAL.outputLanguageTag(input))
        }
    }

    @Test fun presentationSaveFailureKeepsTheChooserAndNeverChangesBackendOrStartsDownload() = runTest {
        val f = Fixture(this)
        runCurrent()
        f.voiceDisk.failAt = 1
        assertFalse(f.coordinator.select(VoiceSetupPreset.MULTILINGUAL))
        assertEquals(VoiceSetupSelection.REQUIRED, f.voice.preferences.value?.setupSelection)
        assertEquals(VoiceSetupPreset.MULTILINGUAL, f.coordinator.target.value)
        assertTrue(f.backendDisk.all.isEmpty())
        assertTrue(f.downloads.isEmpty())
        assertNotNull(f.coordinator.error.value)
    }

    @Test fun backendFailureRetainsAPendingChoiceThatRestoresAndCompletesOnce() = runTest {
        val f = Fixture(this)
        runCurrent()
        f.backendDisk.failAt = 1
        assertFalse(f.coordinator.select(VoiceSetupPreset.MULTILINGUAL))
        assertNotNull(readVoicePreferences(f.voiceDisk.all).setupOperationId)
        assertTrue(f.downloads.isEmpty())
        val restoredVoice = VoicePreferenceStore({ f.voiceDisk }, backgroundScope)
        val restoredBackend = VoiceBackendPreferenceStore({ f.backendDisk }, backgroundScope)
        val resumed = mutableListOf<VoiceSetupPreset>()
        val coordinator = VoiceSetupCoordinator(restoredVoice, restoredBackend, resumed::add)
        runCurrent()
        assertTrue(coordinator.resumePending())
        assertEquals(listOf(VoiceSetupPreset.MULTILINGUAL), resumed)
        assertNull(restoredVoice.preferences.value?.setupOperationId)
        assertFalse(coordinator.resumePending())
        assertEquals(1, resumed.size)
    }

    @Test fun finalJournalSaveFailureCannotClaimCompletedSetupOrStartDownloads() = runTest {
        val f = Fixture(this)
        runCurrent()
        f.voiceDisk.failAt = 2
        assertFalse(f.coordinator.select(VoiceSetupPreset.ENGLISH))
        assertNotNull(f.voice.preferences.value?.setupOperationId)
        assertNotNull(readVoicePreferences(f.voiceDisk.all).setupOperationId)
        assertEquals(VoiceSpeechBackend.POCKET_CPU.name, f.backendDisk.getString("backend", null))
        assertTrue(f.downloads.isEmpty())
        assertTrue(f.coordinator.resumePending())
        assertEquals(listOf(VoiceSetupPreset.ENGLISH), f.downloads)
    }

    @Test fun completedSetupNeverReappliesOverManualChangesAndExplicitSwitchStillWorks() = runTest {
        val f = Fixture(this)
        runCurrent()
        assertTrue(f.coordinator.select(VoiceSetupPreset.ENGLISH))
        val manual = requireNotNull(f.voice.preferences.value).copy(language = "fr-CA", recognitionModel = VoiceRecognitionModel.ZIPFORMER_FR, translationMode = true, spokenReplies = false)
        f.voice.save(manual)
        f.backend.save(requireNotNull(f.backend.state.value).value.copy(backend = VoiceSpeechBackend.CPU))
        runCurrent()
        assertFalse(f.coordinator.resumePending())
        assertEquals(manual, f.voice.preferences.value)
        assertEquals(VoiceSpeechBackend.CPU, f.backend.state.value?.value?.backend)
        assertEquals(1, f.downloads.size)
        assertTrue(f.coordinator.select(VoiceSetupPreset.MULTILINGUAL))
        assertEquals("fr-CA", f.voice.preferences.value?.language)
        assertEquals(listOf(VoiceSetupPreset.ENGLISH, VoiceSetupPreset.MULTILINGUAL), f.downloads)
    }

    @Test fun manualSetupAbandonsPendingRecoveryWithoutChangingTheSelectedModelValues() = runTest {
        val f = Fixture(this)
        runCurrent()
        f.backendDisk.failAt = 1
        assertFalse(f.coordinator.select(VoiceSetupPreset.MULTILINGUAL))
        val previous = requireNotNull(f.voice.preferences.value)
        assertTrue(f.coordinator.abandon())
        val manual = requireNotNull(f.voice.preferences.value)
        assertEquals(previous.copy(setupSelection = VoiceSetupSelection.EXISTING, setupOperationId = null), manual)
        assertNull(f.coordinator.target.value)
        assertNull(f.coordinator.error.value)
        assertFalse(f.coordinator.resumePending())
        assertTrue(f.downloads.isEmpty())
    }

    @Test fun failedManualSetupSaveKeepsThePendingTargetAvailableForRetry() = runTest {
        val f = Fixture(this)
        runCurrent()
        f.backendDisk.failAt = 1
        assertFalse(f.coordinator.select(VoiceSetupPreset.MULTILINGUAL))
        val previous = requireNotNull(f.voice.preferences.value)
        f.voiceDisk.failAt = f.voiceDisk.commits + 1
        assertFalse(f.coordinator.abandon())
        assertEquals(previous, f.voice.preferences.value)
        assertEquals(previous.setupOperationId, readVoicePreferences(f.voiceDisk.all).setupOperationId)
        assertEquals(VoiceSetupPreset.MULTILINGUAL, f.coordinator.target.value)
        assertNotNull(f.coordinator.error.value)
        assertTrue(f.downloads.isEmpty())
    }

    @Test fun openingVoiceNeverStartsThePreviousAutomaticThreeModelBundle() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val context = RuntimeEnvironment.getApplication()
        val views = ViewModelStore()
        val jobs = mutableListOf<Job>()
        val installPreferences = context.getSharedPreferences(VoicePluginInstall.WORK, Context.MODE_PRIVATE)
        if (runCatching { WorkManager.getInstance(context) }.isFailure) {
            WorkManager.initialize(context, androidx.work.Configuration.Builder().build())
        }
        VoicePluginInstall.cancel(context)
        installPreferences.edit().clear().commit()
        try {
            for (selection in listOf(VoiceSetupSelection.REQUIRED, VoiceSetupSelection.EXISTING, VoiceSetupSelection.ENGLISH)) {
                val f = Fixture(this)
                runCurrent()
                f.voice.save(requireNotNull(f.voice.preferences.value).copy(setupSelection = selection))
                runCurrent()
                val model = VoicePreferencesViewModel(context, f.voice, f.backend)
                views.put("voice", model)
                jobs += requireNotNull(model.viewModelScope.coroutineContext[Job])
                model.onVoiceLaunch()
                assertNull(context.getSystemService(JobScheduler::class.java).getPendingJob(VoicePluginInstall.JOB_ID))
                assertTrue(installPreferences.all.isEmpty())
                views.clear()
                jobs.last().join()
            }
        } finally {
            views.clear()
            jobs.forEach { it.join() }
            VoicePluginInstall.cancel(context)
            installPreferences.edit().clear().commit()
            Dispatchers.resetMain()
        }
    }

    @Test fun invalidPendingRecordsCannotStartARecoveryDownload() = runTest {
        val f = Fixture(this)
        runCurrent()
        assertNull(readVoicePreferences(mapOf("voice_setup_selection" to "MULTILINGUAL", "voice_setup_operation" to "bad-id")).setupOperationId)
        assertNull(readVoicePreferences(mapOf("voice_setup_selection" to "EXISTING", "voice_setup_operation" to UUID.randomUUID().toString())).setupOperationId)
        val changed = VoiceSetupPreset.MULTILINGUAL.preferences(requireNotNull(f.voice.preferences.value), UUID.randomUUID().toString()).copy(recognitionModel = VoiceRecognitionModel.MOONSHINE_TINY)
        f.voice.save(changed)
        runCurrent()
        assertFalse(f.coordinator.resumePending())
        assertEquals(changed, f.voice.preferences.value)
        assertTrue(f.downloads.isEmpty())
    }

    @Test fun queuedOlderPreferencesCannotOverwriteConfirmedPresetWrites() = runTest {
        val f = Fixture(this)
        runCurrent()
        f.voice.save(requireNotNull(f.voice.preferences.value).copy(captions = false))
        f.backend.save(requireNotNull(f.backend.state.value).value.copy(backend = VoiceSpeechBackend.CPU))
        assertTrue(f.coordinator.select(VoiceSetupPreset.MULTILINGUAL))
        runCurrent()
        assertEquals(VoiceSetupSelection.MULTILINGUAL, readVoicePreferences(f.voiceDisk.all).setupSelection)
        assertEquals(VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU.name, f.backendDisk.getString("backend", null))
        assertFalse(requireNotNull(f.voice.preferences.value).captions)
        assertEquals(1, f.downloads.size)
    }
}
