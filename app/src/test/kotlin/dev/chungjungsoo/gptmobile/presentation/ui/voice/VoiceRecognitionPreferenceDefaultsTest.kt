package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionCompute
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionModel
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class VoiceRecognitionPreferenceDefaultsTest {
    private fun disk() = ApplicationProvider.getApplicationContext<Application>()
        .getSharedPreferences("voice-recognition-default-${UUID.randomUUID()}", Context.MODE_PRIVATE)

    @Test fun freshPreferencesAndBothLanguagePresetsKeepNemotronAutomaticWithCpuInstallBaseline() {
        val fresh = readVoicePreferences(emptyMap<String, Any>())
        assertEquals(VoiceRecognitionModel.NEMOTRON_3_5, fresh.recognitionModel)
        assertEquals(VoiceRecognitionCompute.CPU, fresh.recognitionCompute)
        assertTrue(fresh.recognitionComputeAutomatic)
        assertTrue(fresh.recognitionConfiguration.automaticCompute)
        for (preset in VoiceSetupPreset.entries) {
            val selected = preset.preferences(fresh, UUID.randomUUID().toString())
            assertEquals(VoiceRecognitionModel.NEMOTRON_3_5, selected.recognitionModel)
            assertEquals(VoiceRecognitionCompute.CPU, selected.recognitionCompute)
            assertTrue(selected.recognitionComputeAutomatic)
            assertTrue(preset.plan().matchesRecognition(selected.recognitionConfiguration))
            assertFalse(preset.plan().matchesRecognition(selected.recognitionConfiguration.copy(compute = VoiceRecognitionCompute.NPU)))
            assertFalse(preset.plan().matchesRecognition(selected.recognitionConfiguration.copy(model = VoiceRecognitionModel.MOONSHINE_TINY)))
            assertFalse(preset.plan().matchesRecognition(selected.recognitionConfiguration.copy(compute = VoiceRecognitionCompute.GPU)))
        }
    }

    @Test fun validLegacyModelAndComputeRemainExplicitEvenWhenNpuIsEligible() {
        for (compute in VoiceRecognitionCompute.entries) {
            val restored = readVoicePreferences(
                mapOf("recognition_model" to "nemotron-3.5", "recognition_compute" to compute.name),
                defaultRecognitionCompute = VoiceRecognitionCompute.NPU
            )
            assertEquals(compute, restored.recognitionCompute)
            assertFalse(restored.recognitionComputeAutomatic)
        }
        val tiny = readVoicePreferences(
            mapOf("recognition_model" to "moonshine-tiny", "recognition_compute" to "CPU"),
            defaultRecognitionCompute = VoiceRecognitionCompute.NPU
        )
        assertEquals(VoiceRecognitionModel.MOONSHINE_TINY, tiny.recognitionModel)
        assertEquals(VoiceRecognitionCompute.CPU, tiny.recognitionCompute)
        assertFalse(tiny.recognitionComputeAutomatic)
    }

    @Test fun effectiveAutomaticPlacementTracksReadinessInsteadOfTheLastSavedProcessor() {
        val automatic = mapOf("recognition_model" to "nemotron-3.5", "recognition_compute" to "CPU", "recognition_compute_automatic" to true)
        val ready = readVoicePreferences(automatic, defaultRecognitionCompute = VoiceRecognitionCompute.NPU)
        assertEquals(VoiceRecognitionCompute.NPU, ready.recognitionCompute)
        assertTrue(ready.recognitionComputeAutomatic)
        val unready = readVoicePreferences(automatic + ("recognition_compute" to "NPU"), defaultRecognitionCompute = VoiceRecognitionCompute.CPU)
        assertEquals(VoiceRecognitionCompute.CPU, unready.recognitionCompute)
        assertTrue(unready.recognitionComputeAutomatic)
    }

    @Test fun automaticReadinessCompletesBeforeInitialPreferencesArePublished() = runTest {
        val saved = disk()
        val ready = CompletableDeferred<VoiceRecognitionCompute>()
        var probes = 0
        val store = VoicePreferenceStore({ saved }, backgroundScope, resolveRecognitionCompute = { model ->
            assertEquals(VoiceRecognitionModel.NEMOTRON_3_5, model)
            probes++
            ready.await()
        })
        runCurrent()
        assertEquals(1, probes)
        assertNull(store.preferences.value)
        ready.complete(VoiceRecognitionCompute.NPU)
        runCurrent()
        assertEquals(VoiceRecognitionCompute.NPU, store.preferences.value?.recognitionCompute)
        assertTrue(requireNotNull(store.preferences.value).recognitionComputeAutomatic)
    }

    @Test fun savedExplicitCpuNeverRunsTheDefaultRuntimeProbe() = runTest {
        val saved = disk()
        saved.edit().putString("recognition_model", "nemotron-3.5").putString("recognition_compute", "CPU").commit()
        val store = VoicePreferenceStore({ saved }, backgroundScope, resolveRecognitionCompute = { error("Explicit CPU must not probe the NPU") })
        runCurrent()
        assertEquals(VoiceRecognitionCompute.CPU, store.preferences.value?.recognitionCompute)
        assertFalse(requireNotNull(store.preferences.value).recognitionComputeAutomatic)
        assertEquals(store.preferences.value, store.refreshRecognitionDefault())
        assertNull(store.saveError.value)
    }

    @Test fun savingAnUnavailableAutomaticDefaultDoesNotPreventNpuOnALaterReadyLaunch() = runTest {
        val saved = disk()
        val first = VoicePreferenceStore({ saved }, backgroundScope, resolveRecognitionCompute = { VoiceRecognitionCompute.CPU })
        runCurrent()
        first.save(requireNotNull(first.preferences.value).copy(captions = false))
        runCurrent()
        assertTrue(saved.getBoolean("recognition_compute_automatic", false))
        assertEquals("CPU", saved.getString("recognition_compute", null))
        val ready = VoicePreferenceStore({ saved }, backgroundScope, resolveRecognitionCompute = { VoiceRecognitionCompute.NPU })
        runCurrent()
        assertEquals(VoiceRecognitionCompute.NPU, ready.preferences.value?.recognitionCompute)
        assertTrue(requireNotNull(ready.preferences.value).recognitionComputeAutomatic)
        assertFalse(requireNotNull(ready.preferences.value).captions)
    }

    @Test fun unavailableRuntimeSelectsCpuBeforeTheNextCaptureAndKeepsTheAutomaticPreference() = runTest {
        val saved = disk()
        var available = true
        val store = VoicePreferenceStore({ saved }, backgroundScope, resolveRecognitionCompute = {
            if (available) VoiceRecognitionCompute.NPU else throw IllegalStateException("runtime changed")
        })
        runCurrent()
        assertEquals(VoiceRecognitionCompute.NPU, store.preferences.value?.recognitionCompute)
        available = false
        val refreshed = requireNotNull(store.refreshRecognitionDefault())
        assertEquals(VoiceRecognitionCompute.CPU, refreshed.recognitionCompute)
        assertTrue(refreshed.recognitionComputeAutomatic)
        assertNull(store.saveError.value)
    }

    @Test fun delayedReadinessCannotOverwriteAConcurrentExplicitCpuSelection() = runTest {
        val saved = disk()
        val ready = CompletableDeferred<VoiceRecognitionCompute>()
        var first = true
        val store = VoicePreferenceStore({ saved }, backgroundScope, resolveRecognitionCompute = {
            if (first) VoiceRecognitionCompute.CPU.also { first = false } else ready.await()
        })
        runCurrent()
        val refresh = launch { store.refreshRecognitionDefault() }
        runCurrent()
        store.save(requireNotNull(store.preferences.value).copy(recognitionCompute = VoiceRecognitionCompute.CPU, recognitionComputeAutomatic = false))
        ready.complete(VoiceRecognitionCompute.NPU)
        runCurrent()
        refresh.join()
        assertEquals(VoiceRecognitionCompute.CPU, store.preferences.value?.recognitionCompute)
        assertFalse(requireNotNull(store.preferences.value).recognitionComputeAutomatic)
        assertFalse(saved.getBoolean("recognition_compute_automatic", true))
    }

    @Test fun changedAutomaticComputePersistsPreviouslyQueuedVolumeRateAndCaptionChanges() = runTest {
        val saved = disk()
        var compute = VoiceRecognitionCompute.CPU
        val store = VoicePreferenceStore({ saved }, backgroundScope, resolveRecognitionCompute = { compute })
        runCurrent()
        val requested = requireNotNull(store.preferences.value).copy(
            captions = false,
            rate = 1.25f,
            tuning = VoiceTuningPreferences(speechVolume = 1.7f)
        )
        store.save(requested)
        compute = VoiceRecognitionCompute.NPU
        assertEquals(requested.copy(recognitionCompute = VoiceRecognitionCompute.NPU), store.refreshRecognitionDefault())
        runCurrent()
        assertEquals("NPU", saved.getString("recognition_compute", null))
        assertTrue(saved.getBoolean("recognition_compute_automatic", false))
        assertFalse(saved.getBoolean("captions", true))
        assertEquals(1.25f, saved.getFloat("rate", 0f))
        assertEquals(1.7f, saved.getFloat("speech_volume", 0f))
    }

    @Test fun unchangedAutomaticComputeDoesNotAddWritesOrInvalidateAQueuedSave() = runTest {
        val saved = disk()
        val store = VoicePreferenceStore({ saved }, backgroundScope, resolveRecognitionCompute = { VoiceRecognitionCompute.CPU })
        runCurrent()
        store.refreshRecognitionDefault()
        runCurrent()
        assertTrue(saved.all.isEmpty())
        val requested = requireNotNull(store.preferences.value).copy(rate = .85f)
        store.save(requested)
        assertEquals(requested, store.refreshRecognitionDefault())
        runCurrent()
        assertEquals(.85f, saved.getFloat("rate", 0f))
    }

    @Test fun aNewerUserSaveDisplacesAnEnqueuedAutomaticRefresh() = runTest {
        val saved = disk()
        var compute = VoiceRecognitionCompute.CPU
        val store = VoicePreferenceStore({ saved }, backgroundScope, resolveRecognitionCompute = { compute })
        runCurrent()
        store.save(requireNotNull(store.preferences.value).copy(rate = 1.25f))
        compute = VoiceRecognitionCompute.NPU
        store.refreshRecognitionDefault()
        val newest = requireNotNull(store.preferences.value).copy(
            recognitionCompute = VoiceRecognitionCompute.CPU,
            recognitionComputeAutomatic = false,
            captions = false,
            rate = .8f,
            tuning = VoiceTuningPreferences(speechVolume = .4f)
        )
        store.save(newest)
        runCurrent()
        assertEquals(newest, store.preferences.value)
        assertEquals("CPU", saved.getString("recognition_compute", null))
        assertFalse(saved.getBoolean("recognition_compute_automatic", true))
        assertFalse(saved.getBoolean("captions", true))
        assertEquals(.8f, saved.getFloat("rate", 0f))
        assertEquals(.4f, saved.getFloat("speech_volume", 0f))
    }

    @Test fun unfinishedPresetResumesItsJournalBeforeAutomaticPlacementCanChange() = runTest {
        val saved = disk()
        val operation = UUID.randomUUID().toString()
        saved.edit()
            .putString("voice_setup_selection", VoiceSetupSelection.MULTILINGUAL.name)
            .putString("voice_setup_operation", operation)
            .putString("recognition_model", "nemotron-3.5")
            .putString("recognition_compute", "CPU")
            .putBoolean("recognition_compute_automatic", true)
            .commit()
        val store = VoicePreferenceStore({ saved }, backgroundScope, resolveRecognitionCompute = { error("Do not change the pending configuration") })
        runCurrent()
        val pending = requireNotNull(store.preferences.value)
        assertEquals(operation, pending.setupOperationId)
        assertEquals(VoiceRecognitionCompute.CPU, pending.recognitionCompute)
        assertTrue(pending.recognitionComputeAutomatic)
        assertEquals(pending, store.refreshRecognitionDefault())
        assertEquals(VoiceRecognitionCompute.CPU, readVoicePreferences(saved.all, defaultRecognitionCompute = VoiceRecognitionCompute.NPU).recognitionCompute)
        assertNull(store.saveError.value)
    }

    @Test fun corruptPendingAutomaticGpuCannotCompleteOrDownloadACpuPreset() = runTest {
        val saved = disk()
        saved.edit()
            .putString("voice_setup_selection", VoiceSetupSelection.ENGLISH.name)
            .putString("voice_setup_operation", UUID.randomUUID().toString())
            .putString("recognition_model", "nemotron-3.5")
            .putString("recognition_compute", "GPU")
            .putBoolean("recognition_compute_automatic", true)
            .commit()
        val store = VoicePreferenceStore({ saved }, backgroundScope, resolveRecognitionCompute = { error("Pending configuration is immutable") })
        val backendDisk = disk()
        val backend = VoiceBackendPreferenceStore({ backendDisk }, backgroundScope)
        var downloads = 0
        val setup = VoiceSetupCoordinator(store, backend) { downloads++ }
        runCurrent()
        assertFalse(setup.resumePending())
        assertEquals(0, downloads)
        assertEquals(VoiceRecognitionCompute.GPU, store.preferences.value?.recognitionCompute)
        assertNotNull(setup.error.value)
    }
}
