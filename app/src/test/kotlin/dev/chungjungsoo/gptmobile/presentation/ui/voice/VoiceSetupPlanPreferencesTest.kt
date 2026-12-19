package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionCompute
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionModel
import java.lang.reflect.Proxy
import java.util.UUID
import kotlinx.coroutines.test.TestScope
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class VoiceSetupPlanPreferencesTest {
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
        val voiceDisk = FaultPreferences(context.getSharedPreferences("setup-plan-voice-${UUID.randomUUID()}", Context.MODE_PRIVATE))
        val backendDisk = FaultPreferences(context.getSharedPreferences("setup-plan-backend-${UUID.randomUUID()}", Context.MODE_PRIVATE))
        val voice = VoicePreferenceStore({ voiceDisk }, scope.backgroundScope)
        val backend = VoiceBackendPreferenceStore({ backendDisk }, scope.backgroundScope)
        val downloads = mutableListOf<VoiceSetupPlan>()
        val coordinator = VoiceSetupCoordinator(voice, backend) { plan ->
            assertEquals(plan.install.identity, voiceDisk.getString("voice_setup_plan", null))
            assertEquals(plan.recognition.compute.name, voiceDisk.getString("recognition_compute", null))
            assertEquals(plan.recognition.model.id, voiceDisk.getString("recognition_model", null))
            assertEquals(plan.preset.speechBackend.name, backendDisk.getString("backend", null))
            assertNull(voiceDisk.getString("voice_setup_operation", null))
            downloads += plan
        }
    }

    @Test fun acceptingTheDisplayedNpuPlanPersistsExactlyThatRouteBeforeDownload() = runTest {
        for (preset in VoiceSetupPreset.entries) {
            val f = Fixture(this)
            runCurrent()
            val displayed = preset.plan(VoiceRecognitionCompute.NPU)
            assertTrue(f.coordinator.select(displayed))
            assertEquals(listOf(displayed), f.downloads)
            assertEquals(displayed, f.coordinator.targetPlan.value)
            val saved = requireNotNull(f.voice.preferences.value)
            assertEquals(VoiceRecognitionCompute.NPU, saved.recognitionCompute)
            assertTrue(saved.recognitionComputeAutomatic)
            assertEquals(displayed.install.identity, saved.setupInstallPlan)
            assertEquals(displayed.forcedAlignment, saved.setupForcedAlignment)
            assertNull(saved.setupOperationId)
        }
    }

    @Test fun backendFailureRestoresTheAcceptedNpuPlanWithoutAChangedCapabilityProbe() = runTest {
        val f = Fixture(this)
        runCurrent()
        val accepted = VoiceSetupPreset.MULTILINGUAL.plan(VoiceRecognitionCompute.NPU).withForcedAlignment(false)
        f.backendDisk.failAt = 1
        assertFalse(f.coordinator.select(accepted))
        assertTrue(f.downloads.isEmpty())
        val pending = requireNotNull(f.voice.preferences.value)
        assertNotNull(pending.setupOperationId)
        assertEquals(accepted.install.identity, f.voiceDisk.getString("voice_setup_plan", null))

        var probes = 0
        val restoredVoice = VoicePreferenceStore({ f.voiceDisk }, backgroundScope, resolveRecognitionCompute = {
            probes++
            VoiceRecognitionCompute.CPU
        })
        val restoredBackend = VoiceBackendPreferenceStore({ f.backendDisk }, backgroundScope)
        val resumed = mutableListOf<VoiceSetupPlan>()
        val coordinator = VoiceSetupCoordinator(restoredVoice, restoredBackend) { resumed += it }
        runCurrent()
        assertEquals(0, probes)
        assertEquals(pending, restoredVoice.preferences.value)
        assertEquals(pending, restoredVoice.refreshRecognitionDefault())
        assertEquals(0, probes)
        assertTrue(coordinator.resumePending())
        assertEquals(listOf(accepted), resumed)
        assertEquals(accepted, coordinator.targetPlan.value)
        assertEquals(VoiceRecognitionCompute.NPU, restoredVoice.preferences.value?.recognitionCompute)
        assertEquals(accepted.install.identity, restoredVoice.preferences.value?.setupInstallPlan)
        assertFalse(requireNotNull(restoredVoice.preferences.value).setupForcedAlignment)
        assertFalse(coordinator.resumePending())
        assertEquals(1, resumed.size)
    }

    @Test fun finalJournalSaveFailureKeepsNpuIdentityUntilTheExactRetryCompletes() = runTest {
        val f = Fixture(this)
        runCurrent()
        val plan = VoiceSetupPreset.ENGLISH.plan(VoiceRecognitionCompute.NPU)
        f.voiceDisk.failAt = 2
        assertFalse(f.coordinator.select(plan))
        assertEquals(plan.install.identity, f.voiceDisk.getString("voice_setup_plan", null))
        assertNotNull(f.voiceDisk.getString("voice_setup_operation", null))
        assertTrue(f.downloads.isEmpty())
        assertTrue(f.coordinator.resumePending())
        assertEquals(listOf(plan), f.downloads)
        assertNull(f.voiceDisk.getString("voice_setup_operation", null))
    }

    @Test fun failedInitialSaveRetainsTheDisplayedNpuPlanForExplicitRetryWithoutStartingWork() = runTest {
        val f = Fixture(this)
        runCurrent()
        val displayed = VoiceSetupPreset.MULTILINGUAL.plan(VoiceRecognitionCompute.NPU)
        f.voiceDisk.failAt = 1
        assertFalse(f.coordinator.select(displayed))
        assertEquals(VoiceSetupSelection.REQUIRED, f.voice.preferences.value?.setupSelection)
        assertEquals(displayed, f.coordinator.targetPlan.value)
        assertTrue(f.backendDisk.all.isEmpty())
        assertTrue(f.downloads.isEmpty())
        assertNotNull(f.coordinator.error.value)
        assertTrue(f.coordinator.select(requireNotNull(f.coordinator.targetPlan.value)))
        assertEquals(listOf(displayed), f.downloads)
    }

    @Test fun malformedSavedPlanAndContradictoryProcessorCannotScheduleAnotherRoute() = runTest {
        val plan = VoiceSetupPreset.MULTILINGUAL.plan(VoiceRecognitionCompute.NPU)
        for (change in listOf<(VoicePreferences) -> VoicePreferences>(
            { it.copy(setupInstallPlan = "broken") },
            { it.copy(setupInstallPlan = "") },
            { it.copy(recognitionCompute = VoiceRecognitionCompute.CPU) },
            { it.copy(setupForcedAlignment = false) }
        )) {
            val f = Fixture(this)
            runCurrent()
            val pending = change(plan.preferences(requireNotNull(f.voice.preferences.value), UUID.randomUUID().toString()))
            assertTrue(f.voice.saveConfirmed(pending, requireNotNull(f.voice.preferences.value)))
            val restoredVoice = VoicePreferenceStore({ f.voiceDisk }, backgroundScope, resolveRecognitionCompute = { error("Pending plans must not probe") })
            val restoredBackend = VoiceBackendPreferenceStore({ f.backendDisk }, backgroundScope)
            var downloads = 0
            val restored = VoiceSetupCoordinator(restoredVoice, restoredBackend) { downloads++ }
            runCurrent()
            assertFalse(restored.resumePending())
            assertEquals(0, downloads)
            assertNotNull(restored.error.value)
            assertNotNull(restoredVoice.preferences.value?.setupOperationId)
            assertTrue(f.backendDisk.all.isEmpty())
        }
    }

    @Test fun pendingLegacyEnglishChoiceStillDownloadsTinyCpuOnce() = runTest {
        val f = Fixture(this)
        runCurrent()
        val legacy = VoiceSetupPreset.ENGLISH.preferences(requireNotNull(f.voice.preferences.value), UUID.randomUUID().toString(), forcedAlignment = false).copy(
            recognitionModel = VoiceRecognitionModel.MOONSHINE_TINY,
            recognitionComputeAutomatic = false,
            setupInstallPlan = null
        )
        assertTrue(f.voice.saveConfirmed(legacy, requireNotNull(f.voice.preferences.value)))
        assertTrue(f.coordinator.resumePending())
        val downloaded = f.downloads.single()
        assertEquals(VoiceRecognitionModel.MOONSHINE_TINY, downloaded.recognition.model)
        assertEquals(VoiceRecognitionCompute.CPU, downloaded.recognition.compute)
        assertEquals(208_000_515L, downloaded.downloadBytes)
        assertFalse(requireNotNull(f.voice.preferences.value).recognitionComputeAutomatic)
        assertFalse(f.coordinator.resumePending())
        assertEquals(1, f.downloads.size)
    }

    @Test fun completedPlanDoesNotRescheduleOrOverwriteLaterExplicitModelChoices() = runTest {
        val f = Fixture(this)
        runCurrent()
        assertTrue(f.coordinator.select(VoiceSetupPreset.ENGLISH.plan(VoiceRecognitionCompute.NPU)))
        val manual = requireNotNull(f.voice.preferences.value).copy(
            recognitionModel = VoiceRecognitionModel.MOONSHINE_TINY,
            recognitionCompute = VoiceRecognitionCompute.CPU,
            recognitionComputeAutomatic = false
        )
        assertTrue(f.voice.saveConfirmed(manual, requireNotNull(f.voice.preferences.value)))
        val restoredVoice = VoicePreferenceStore({ f.voiceDisk }, backgroundScope, resolveRecognitionCompute = { error("Explicit CPU must stay explicit") })
        val restoredBackend = VoiceBackendPreferenceStore({ f.backendDisk }, backgroundScope)
        var resumed = 0
        val coordinator = VoiceSetupCoordinator(restoredVoice, restoredBackend) { resumed++ }
        runCurrent()
        assertFalse(coordinator.resumePending())
        assertEquals(0, resumed)
        assertEquals(manual, restoredVoice.preferences.value)
        assertEquals(1, f.downloads.size)
    }

    @Test fun abandoningAPendingNpuPlanClearsItsJournalAndNeverRestartsIt() = runTest {
        val f = Fixture(this)
        runCurrent()
        f.backendDisk.failAt = 1
        assertFalse(f.coordinator.select(VoiceSetupPreset.MULTILINGUAL.plan(VoiceRecognitionCompute.NPU)))
        assertTrue(f.coordinator.abandon())
        val abandoned = requireNotNull(f.voice.preferences.value)
        assertEquals(VoiceSetupSelection.EXISTING, abandoned.setupSelection)
        assertNull(abandoned.setupOperationId)
        assertNull(abandoned.setupInstallPlan)
        assertNull(f.coordinator.targetPlan.value)
        val restoredVoice = VoicePreferenceStore({ f.voiceDisk }, backgroundScope, resolveRecognitionCompute = { VoiceRecognitionCompute.NPU })
        val restoredBackend = VoiceBackendPreferenceStore({ f.backendDisk }, backgroundScope)
        var resumed = 0
        val coordinator = VoiceSetupCoordinator(restoredVoice, restoredBackend) { resumed++ }
        runCurrent()
        assertFalse(coordinator.resumePending())
        assertEquals(0, resumed)
        assertTrue(f.downloads.isEmpty())
    }

    @Test fun failedAbandonSavePreservesTheExactNpuChoiceForRetry() = runTest {
        val f = Fixture(this)
        runCurrent()
        val plan = VoiceSetupPreset.MULTILINGUAL.plan(VoiceRecognitionCompute.NPU).withForcedAlignment(false)
        f.backendDisk.failAt = 1
        assertFalse(f.coordinator.select(plan))
        val pending = requireNotNull(f.voice.preferences.value)
        f.voiceDisk.failAt = f.voiceDisk.commits + 1
        assertFalse(f.coordinator.abandon())
        assertEquals(pending, f.voice.preferences.value)
        assertEquals(plan, f.coordinator.targetPlan.value)
        assertEquals(plan.install.identity, f.voiceDisk.getString("voice_setup_plan", null))
        assertTrue(f.downloads.isEmpty())
        assertTrue(f.coordinator.resumePending())
        assertEquals(listOf(plan), f.downloads)
    }
}
