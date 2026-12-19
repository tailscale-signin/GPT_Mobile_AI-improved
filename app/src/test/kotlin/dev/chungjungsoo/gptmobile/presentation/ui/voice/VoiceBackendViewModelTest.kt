package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.app.Application
import android.content.Context
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import dev.chungjungsoo.gptmobile.data.database.entity.ProviderConnection
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.voice.KokoroModelVariant
import dev.chungjungsoo.gptmobile.data.voice.KokoroVoice
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelState
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStatus
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStore
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeKokoroBucket
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechCatalog
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechEngine
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechModelStore
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeVoicePhraseEngineFactory
import dev.chungjungsoo.gptmobile.data.voice.PocketCaptionModelStore
import dev.chungjungsoo.gptmobile.data.voice.PocketCompiledSpeechModelStore
import dev.chungjungsoo.gptmobile.data.voice.PocketForcedAlignmentModelStore
import dev.chungjungsoo.gptmobile.data.voice.PocketPortugal
import dev.chungjungsoo.gptmobile.data.voice.PortugueseSpeechCatalog
import dev.chungjungsoo.gptmobile.data.voice.PortugueseSpeechModelStore
import dev.chungjungsoo.gptmobile.data.voice.VoiceAzoresIsland
import dev.chungjungsoo.gptmobile.data.voice.VoiceBackendCapabilityStore
import dev.chungjungsoo.gptmobile.data.voice.VoicePhraseEngine
import dev.chungjungsoo.gptmobile.data.voice.VoicePortugueseProfile
import dev.chungjungsoo.gptmobile.data.voice.VoicePortugueseRegion
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechBackend
import dev.chungjungsoo.gptmobile.data.voice.VoiceSynthesisPreferences
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class VoiceBackendViewModelTest {
    @Test fun auditionUsesTheCandidateVoiceWithoutSavingItChangingTheActiveFactoryOrInstallingModels() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val applicationScope = CoroutineScope(SupervisorJob() + dispatcher)
        val owners = ViewModelStore()
        try {
            val disk = context().getSharedPreferences(UUID.randomUUID().toString(), Context.MODE_PRIVATE)
            disk.edit().putString("backend", VoiceSpeechBackend.PORTUGUESE_CPU.name).putString("portuguese_voice", "portuguese-f3").commit()
            val preferences = VoiceBackendPreferenceStore({ disk }, applicationScope)
            val settings = mockk<SettingRepository>()
            every { settings.observeProviderConnections() } returns MutableStateFlow(emptyList())
            val portuguese = mockk<PortugueseSpeechModelStore>(relaxed = true)
            every { portuguese.state } returns MutableStateFlow(LocalVoiceModelState(LocalVoiceModelStatus.READY))
            every { portuguese.enhancedState } returns MutableStateFlow(LocalVoiceModelState(LocalVoiceModelStatus.NOT_INSTALLED))
            every { portuguese.isReady(any()) } answers { firstArg<String>() == "portuguese-f3" }
            val model = VoiceBackendViewModel(context(), settings, preferences, dispatcher, createPortugueseStore = { portuguese })
            owners.put("voice", model)
            runCurrent()
            val original = model.state.value
            val audition = model.previewSettings(PortugueseSpeechCatalog.ENHANCED_MALE, VoicePreferences())
            assertEquals(PortugueseSpeechCatalog.ENHANCED_MALE, audition.streamingVoiceId)
            assertFalse(audition.factory.isReady())
            assertTrue(original.factory.isReady())
            assertSame(original.factory, model.state.value.factory)
            assertEquals("portuguese-f3", model.state.value.streamingVoiceId)
            assertEquals("portuguese-f3", disk.getString("portuguese_voice", null))
            assertEquals("portuguese-f3", preferences.state.value?.value?.portugueseVoiceId)
            coVerify(exactly = 0) { portuguese.install(any()) }
            assertTrue(runCatching { model.previewSettings("unsupported-voice", VoicePreferences()) }.exceptionOrNull() is IllegalArgumentException)
            assertEquals("portuguese-f3", disk.getString("portuguese_voice", null))
        } finally {
            owners.clear()
            applicationScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test fun enhancedPortugueseSelectionKeepsSavedIdentityAndUsesOnlyItsOwnPack() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val applicationScope = CoroutineScope(SupervisorJob() + dispatcher)
        val owners = ViewModelStore()
        try {
            val disk = context().getSharedPreferences(UUID.randomUUID().toString(), Context.MODE_PRIVATE)
            disk.edit().putString("backend", VoiceSpeechBackend.PORTUGUESE_CPU.name).putString("portuguese_voice", "portuguese-m1").commit()
            val preferences = VoiceBackendPreferenceStore({ disk }, applicationScope)
            val settings = mockk<SettingRepository>()
            every { settings.observeProviderConnections() } returns MutableStateFlow(emptyList())
            val portuguese = mockk<PortugueseSpeechModelStore>(relaxed = true)
            val legacy = MutableStateFlow(LocalVoiceModelState(LocalVoiceModelStatus.READY))
            val enhanced = MutableStateFlow(LocalVoiceModelState(LocalVoiceModelStatus.NOT_INSTALLED))
            every { portuguese.state } returns legacy
            every { portuguese.enhancedState } returns enhanced
            every { portuguese.isReady(any()) } answers {
                if (firstArg<String>() in listOf("portuguese-f3", "portuguese-m1")) true else enhanced.value.status == LocalVoiceModelStatus.READY
            }
            val model = VoiceBackendViewModel(context(), settings, preferences, dispatcher, createPortugueseStore = { portuguese })
            owners.put("voice", model)
            runCurrent()
            assertTrue(model.state.value.factory.isReady())
            model.selectStreamingVoice(PortugueseSpeechCatalog.ENHANCED_FEMALE)
            runCurrent()
            assertEquals(PortugueseSpeechCatalog.ENHANCED_FEMALE, disk.getString("portuguese_voice", null))
            assertEquals(LocalVoiceModelStatus.NOT_INSTALLED, model.state.value.portugueseModel?.status)
            assertFalse(model.state.value.factory.isReady())
            assertFalse(model.state.value.translationModelReady("pt-PT", PortugueseSpeechCatalog.ENHANCED_MALE))
            assertTrue(model.state.value.translationModelReady("pt-PT", "portuguese-m1"))
            coVerify(exactly = 0) { portuguese.install(any()) }
            model.installPortugueseModel()
            runCurrent()
            coVerify(exactly = 1) { portuguese.install(PortugueseSpeechCatalog.ENHANCED_FEMALE) }
            enhanced.value = LocalVoiceModelState(LocalVoiceModelStatus.READY)
            runCurrent()
            assertTrue(model.state.value.factory.isReady())
            assertTrue(model.state.value.translationModelReady("pt-PT", PortugueseSpeechCatalog.ENHANCED_MALE))
            val restored = VoiceBackendPreferenceStore({ disk }, applicationScope)
            runCurrent()
            assertEquals(PortugueseSpeechCatalog.ENHANCED_FEMALE, restored.state.value?.value?.portugueseVoiceId)
            model.selectStreamingVoice("portuguese-m1")
            runCurrent()
            assertEquals("portuguese-m1", disk.getString("portuguese_voice", null))
            assertTrue(model.state.value.factory.isReady())
        } finally {
            owners.clear()
            applicationScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test fun portugueseVoiceAndProfileSurvivePreparationSupersessionWithoutDoubleApplyingTempo() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val applicationScope = CoroutineScope(SupervisorJob() + dispatcher)
        val owners = ViewModelStore()
        try {
            val saved = context().getSharedPreferences(UUID.randomUUID().toString(), Context.MODE_PRIVATE)
            saved.edit().putString("backend", VoiceSpeechBackend.PORTUGUESE_CPU.name).putString("portuguese_voice", "portuguese-f3").commit()
            val preferences = VoiceBackendPreferenceStore({ saved }, applicationScope)
            val settings = mockk<SettingRepository>()
            every { settings.observeProviderConnections() } returns MutableStateFlow(emptyList())
            val portuguese = mockk<PortugueseSpeechModelStore>(relaxed = true)
            every { portuguese.state } returns MutableStateFlow(LocalVoiceModelState(LocalVoiceModelStatus.READY))
            every { portuguese.enhancedState } returns MutableStateFlow(LocalVoiceModelState(LocalVoiceModelStatus.NOT_INSTALLED))
            every { portuguese.stateForVoice(any()) } returns portuguese.state
            every { portuguese.isReady(any()) } returns true
            val model = VoiceBackendViewModel(context(), settings, preferences, dispatcher, createPortugueseStore = { portuguese })
            owners.put("voice", model)
            runCurrent()
            assertTrue(model.state.value.loaded)
            assertEquals("pt-PT", model.state.value.synthesisProfile(VoiceSynthesisPreferences()).tag)
            assertEquals("portuguese-f3", model.state.value.streamingVoiceId)
            val profile = VoicePortugueseProfile(VoicePortugueseRegion.AZORES, VoiceAzoresIsland.SAO_MIGUEL, .5f)
            model.configurePortuguese(profile)
            assertFalse(model.state.value.loaded)
            model.selectBackend(VoiceSpeechBackend.CPU)
            assertEquals(VoiceSpeechBackend.CPU, model.state.value.backend)
            assertEquals("portuguese-f3", model.selectedPortugueseVoiceId())
            model.selectBackend(VoiceSpeechBackend.PORTUGUESE_CPU)
            assertEquals("portuguese-f3", model.selectedPortugueseVoiceId())
            model.configureSpeech(KokoroVoice.HEART, 1.5f)
            runCurrent()
            assertTrue(model.state.value.loaded)
            assertTrue(model.state.value.factory.isReady())
            val ordinary = model.state.value.factory
            val translated = model.translationFactory("pt-PT", "portuguese-m1", profile)
            assertEquals(VoiceSpeechBackend.PORTUGUESE_CPU, translated.selectedBackend)
            assertTrue(translated.identity.contains("AZORES:SAO_MIGUEL:${.5f.toBits()}"))
            assertTrue(translated.identity.endsWith("voice=portuguese-m1"))
            assertSame(ordinary, model.state.value.factory)
            assertTrue(runCatching { model.translationFactory("pt-PT", "rafael", profile) }.exceptionOrNull() is IllegalArgumentException)
            model.selectStreamingVoice("portuguese-m1")
            runCurrent()
            assertEquals("portuguese-m1", saved.getString("portuguese_voice", null))
            assertEquals("portuguese-m1", model.selectedPortugueseVoiceId())
            coVerify(exactly = 0) { portuguese.install() }
        } finally {
            owners.clear()
            applicationScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test fun portugueseRemovalCancelsAndWaitsForTheInstallOwner() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val applicationScope = CoroutineScope(SupervisorJob() + dispatcher)
        val owners = ViewModelStore()
        val finish = CompletableDeferred<Unit>()
        try {
            val disk = context().getSharedPreferences(UUID.randomUUID().toString(), Context.MODE_PRIVATE)
            disk.edit().putString("backend", VoiceSpeechBackend.PORTUGUESE_CPU.name).commit()
            val preferences = VoiceBackendPreferenceStore({ disk }, applicationScope)
            val settings = mockk<SettingRepository>()
            every { settings.observeProviderConnections() } returns MutableStateFlow(emptyList())
            val portuguese = mockk<PortugueseSpeechModelStore>(relaxed = true)
            every { portuguese.state } returns MutableStateFlow(LocalVoiceModelState(LocalVoiceModelStatus.NOT_INSTALLED))
            every { portuguese.enhancedState } returns MutableStateFlow(LocalVoiceModelState(LocalVoiceModelStatus.NOT_INSTALLED))
            coEvery { portuguese.install() } coAnswers {
                withContext(NonCancellable) { finish.await() }
                Unit
            }
            val model = VoiceBackendViewModel(context(), settings, preferences, dispatcher, createPortugueseStore = { portuguese })
            owners.put("voice", model)
            runCurrent()
            model.installStreamingModel()
            runCurrent()
            model.removeStreamingModel()
            runCurrent()
            assertTrue(model.state.value.removingPortugueseModel)
            verify(exactly = 1) { portuguese.cancelInstall() }
            coVerify(exactly = 0) { portuguese.remove() }
            finish.complete(Unit)
            runCurrent()
            coVerify(exactly = 1) { portuguese.remove() }
            assertFalse(model.state.value.removingPortugueseModel)
        } finally {
            finish.complete(Unit)
            owners.clear()
            applicationScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test fun multilingualAlignmentInstallIsExplicitAndRemovalWaitsForCancelledOwner() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val applicationScope = CoroutineScope(SupervisorJob() + dispatcher)
        val owners = ViewModelStore()
        val finishInstall = CompletableDeferred<Unit>()
        try {
            val saved = context().getSharedPreferences(UUID.randomUUID().toString(), Context.MODE_PRIVATE)
            saved.edit().putString("backend", VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU.name)
                .putStringSet("streaming_voices", setOf("POCKET_MULTILINGUAL=estelle")).commit()
            val preferences = VoiceBackendPreferenceStore({ saved }, applicationScope)
            val settings = mockk<SettingRepository>()
            every { settings.observeProviderConnections() } returns MutableStateFlow(emptyList())
            val models = streamingModelFixture()
            every { models.state } returns MutableStateFlow(emptyMap())
            val captions = mockk<PocketForcedAlignmentModelStore>(relaxed = true)
            every { captions.state } returns MutableStateFlow(LocalVoiceModelState())
            coEvery { captions.install() } coAnswers {
                withContext(NonCancellable) { finishInstall.await() }
                Unit
            }
            val model = VoiceBackendViewModel(context(), settings, preferences, dispatcher, createStreamingStore = { _, _ -> models }, createPocketForcedAlignmentStore = { captions })
            owners.put("voice", model)
            runCurrent()
            coVerify(exactly = 0) { captions.install() }
            coVerify(exactly = 0) { models.install(any()) }
            coVerify(exactly = 0) { models.installPack(any()) }
            model.installPocketForcedAlignmentModel()
            model.installPocketForcedAlignmentModel()
            runCurrent()
            coVerify(exactly = 1) { captions.install() }
            model.cancelPocketForcedAlignmentModel()
            model.installPocketForcedAlignmentModel()
            runCurrent()
            coVerify(exactly = 1) { captions.install() }
            model.removePocketForcedAlignmentModel()
            runCurrent()
            assertTrue(model.state.value.removingPocketForcedAlignment)
            coVerify(exactly = 0) { captions.remove() }
            finishInstall.complete(Unit)
            runCurrent()
            coVerify(exactly = 1) { captions.remove() }
            assertFalse(model.state.value.removingPocketForcedAlignment)
            assertEquals(VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU, model.state.value.backend)
            assertEquals("estelle", model.state.value.streamingVoiceId)
            coVerify(exactly = 0) { models.install(any()) }
            coVerify(exactly = 0) { models.installPack(any()) }
            coVerify(exactly = 0) { models.remove(any()) }
        } finally {
            finishInstall.complete(Unit)
            owners.clear()
            applicationScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test fun englishCaptionPackAvailabilityRebuildsOnlyTheFactoryAndKeepsTheSelectedVoice() = runTest {
        englishCaptionAvailability(false)
    }

    @Test fun englishAlignmentReadyDuringPreparationCannotPublishTheEarlierLegacyFactory() = runTest {
        englishCaptionAvailability(true)
    }

    @Test fun compiledCaptionPackAvailabilityRebuildsGpuAndNpuFactoriesWithoutDownloadingLegacyWeights() = runTest {
        englishCaptionAvailability(false, VoiceSpeechBackend.POCKET_GPU)
        englishCaptionAvailability(false, VoiceSpeechBackend.POCKET_NPU)
    }

    @Test fun compiledAlignmentReadyDuringPreparationCannotPublishTheEarlierLegacyFactory() = runTest {
        englishCaptionAvailability(true, VoiceSpeechBackend.POCKET_GPU)
        englishCaptionAvailability(true, VoiceSpeechBackend.POCKET_NPU)
    }

    private fun kotlinx.coroutines.test.TestScope.englishCaptionAvailability(becomesReadyDuringPreparation: Boolean, selectedBackend: VoiceSpeechBackend = VoiceSpeechBackend.POCKET_CPU) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val applicationScope = CoroutineScope(SupervisorJob() + dispatcher)
        val owners = ViewModelStore()
        try {
            val saved = context().getSharedPreferences(UUID.randomUUID().toString(), Context.MODE_PRIVATE)
            saved.edit().putString("backend", selectedBackend.name)
                .putStringSet("streaming_voices", setOf("POCKET=marius")).putString("compiled_pocket_voice", "mary").commit()
            val preferences = VoiceBackendPreferenceStore({ saved }, applicationScope)
            val settings = mockk<SettingRepository>()
            every { settings.observeProviderConnections() } returns MutableStateFlow(emptyList())
            val models = streamingModelFixture()
            every { models.state } returns MutableStateFlow(emptyMap())
            val legacy = mockk<PocketCaptionModelStore>(relaxed = true)
            every { legacy.state } returns MutableStateFlow(LocalVoiceModelState())
            val sharedState = MutableStateFlow(LocalVoiceModelState(status = LocalVoiceModelStatus.NOT_INSTALLED))
            val shared = mockk<PocketForcedAlignmentModelStore>(relaxed = true)
            every { shared.state } returns sharedState
            every { shared.isReady() } answers {
                val ready = sharedState.value.status == LocalVoiceModelStatus.READY
                if (!ready && becomesReadyDuringPreparation) {
                    // The background verifier publishes between the factory's snapshot and
                    // the ViewModel publication, while loaded is still false.
                    sharedState.value = LocalVoiceModelState(status = LocalVoiceModelStatus.READY)
                }
                ready
            }
            val compiled = mockk<PocketCompiledSpeechModelStore>(relaxed = true)
            every { compiled.state } returns MutableStateFlow(LocalVoiceModelState())
            val model = VoiceBackendViewModel(
                context(),
                settings,
                preferences,
                dispatcher,
                createStreamingStore = { _, _ -> models },
                createPocketCaptionStore = { legacy },
                createPocketForcedAlignmentStore = { shared },
                createCompiledPocketStore = { compiled }
            )
            owners.put("voice", model)
            runCurrent()
            val original = model.state.value.factory
            assertEquals(selectedBackend, original.selectedBackend)
            if (becomesReadyDuringPreparation) {
                assertTrue(original.residentIdentity.contains(PocketForcedAlignmentModelStore.MODEL_SHA256))
                assertEquals(if (selectedBackend.isCompiledPocket) "mary" else "marius", model.state.value.streamingVoiceId)
                assertTrue(model.state.value.loaded)
                coVerify(exactly = 0) { shared.install() }
                coVerify(exactly = 0) { legacy.install() }
                coVerify(exactly = 0) { models.install(any()) }
                coVerify(exactly = 0) { models.installPack(any()) }
                return
            }
            val legacyIdentity = original.residentIdentity
            assertTrue(legacyIdentity.contains(PocketCaptionModelStore.MODEL_SHA256))
            sharedState.value = LocalVoiceModelState(status = LocalVoiceModelStatus.READY)
            runCurrent()
            val aligned = model.state.value.factory
            assertTrue(aligned.residentIdentity.contains(PocketForcedAlignmentModelStore.MODEL_SHA256))
            assertNotEquals(legacyIdentity, aligned.residentIdentity)
            assertEquals(legacyIdentity, original.residentIdentity)
            assertEquals(selectedBackend, model.state.value.backend)
            assertEquals(if (selectedBackend.isCompiledPocket) "mary" else "marius", model.state.value.streamingVoiceId)
            if (selectedBackend.isCompiledPocket) {
                every { compiled.isReady() } returns true
                model.installStreamingModel()
                runCurrent()
                coVerify(exactly = 1) { compiled.install() }
                coVerify(exactly = 0) { legacy.install() }
            }
            sharedState.value = LocalVoiceModelState(status = LocalVoiceModelStatus.NOT_INSTALLED)
            runCurrent()
            assertEquals(legacyIdentity, model.state.value.factory.residentIdentity)
            coVerify(exactly = 0) { shared.install() }
            coVerify(exactly = 0) { legacy.install() }
            coVerify(exactly = 0) { models.install(any()) }
            coVerify(exactly = 0) { models.installPack(any()) }
            coVerify(exactly = 0) { models.remove(any()) }
        } finally {
            owners.clear()
            applicationScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test fun englishCaptionInstallIsExplicitAndDoesNotReplaceOrDownloadTheVoicePack() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val applicationScope = CoroutineScope(SupervisorJob() + dispatcher)
        val owners = ViewModelStore()
        val finishInstall = CompletableDeferred<Unit>()
        try {
            val saved = context().getSharedPreferences(UUID.randomUUID().toString(), Context.MODE_PRIVATE)
            saved.edit().putString("backend", VoiceSpeechBackend.POCKET_CPU.name)
                .putStringSet("streaming_voices", setOf("POCKET=marius")).commit()
            val preferences = VoiceBackendPreferenceStore({ saved }, applicationScope)
            val settings = mockk<SettingRepository>()
            every { settings.observeProviderConnections() } returns MutableStateFlow(emptyList())
            val models = streamingModelFixture()
            every { models.state } returns MutableStateFlow(emptyMap())
            val captions = mockk<PocketCaptionModelStore>(relaxed = true)
            every { captions.state } returns MutableStateFlow(LocalVoiceModelState())
            coEvery { captions.install() } coAnswers {
                finishInstall.await()
                Unit
            }
            val model = VoiceBackendViewModel(context(), settings, preferences, dispatcher, createStreamingStore = { _, _ -> models }, createPocketCaptionStore = { captions })
            owners.put("voice", model)
            runCurrent()
            val original = model.state.value.factory
            val originalPreferences = saved.all.toMap()
            coVerify(exactly = 0) { captions.install() }
            model.installPocketCaptionModel()
            model.installPocketCaptionModel()
            runCurrent()
            coVerify(exactly = 1) { captions.install() }
            coVerify(exactly = 0) { models.install(any()) }
            coVerify(exactly = 0) { models.installPack(any()) }
            assertEquals(original, model.state.value.factory)
            assertEquals(originalPreferences, saved.all.toMap())
            model.cancelPocketCaptionInstall()
            runCurrent()
            verify(exactly = 1) { captions.cancelInstall() }
            model.cancelPocketCaptionInstall()
            verify(exactly = 1) { captions.cancelInstall() }
        } finally {
            finishInstall.complete(Unit)
            owners.clear()
            applicationScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test fun compiledRemovalWaitsForAnEarlierCpuCaptionInstallToRetire() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val applicationScope = CoroutineScope(SupervisorJob() + dispatcher)
        val owners = ViewModelStore()
        val finishInstall = CompletableDeferred<Unit>()
        try {
            val saved = context().getSharedPreferences(UUID.randomUUID().toString(), Context.MODE_PRIVATE)
            saved.edit().putString("backend", VoiceSpeechBackend.POCKET_CPU.name).commit()
            val preferences = VoiceBackendPreferenceStore({ saved }, applicationScope)
            val settings = mockk<SettingRepository>()
            every { settings.observeProviderConnections() } returns MutableStateFlow(emptyList())
            val models = streamingModelFixture()
            every { models.state } returns MutableStateFlow(emptyMap())
            val speech = mockk<PocketCompiledSpeechModelStore>(relaxed = true)
            every { speech.state } returns MutableStateFlow(LocalVoiceModelState())
            val captions = mockk<PocketCaptionModelStore>(relaxed = true)
            every { captions.state } returns MutableStateFlow(LocalVoiceModelState())
            coEvery { captions.install() } coAnswers {
                withContext(NonCancellable) { finishInstall.await() }
                Unit
            }
            val model = VoiceBackendViewModel(context(), settings, preferences, dispatcher, createStreamingStore = { _, _ -> models }, createCompiledPocketStore = { speech }, createPocketCaptionStore = { captions })
            owners.put("voice", model)
            runCurrent()
            model.installPocketCaptionModel()
            runCurrent()
            model.cancelPocketCaptionInstall()
            runCurrent()
            // A cancelled coroutine can still own a native/file transfer while it retires.
            model.installPocketCaptionModel()
            runCurrent()
            coVerify(exactly = 1) { captions.install() }
            model.selectBackend(VoiceSpeechBackend.POCKET_GPU)
            runCurrent()
            model.removeStreamingModel()
            runCurrent()
            assertTrue(model.state.value.removingCompiledPocket)
            coVerify(exactly = 0) { captions.remove() }
            model.installPocketCaptionModel()
            coVerify(exactly = 1) { captions.install() }
            finishInstall.complete(Unit)
            runCurrent()
            assertFalse(model.state.value.removingCompiledPocket)
            coVerify(exactly = 1) { speech.remove() }
            coVerify(exactly = 1) { captions.remove() }
        } finally {
            finishInstall.complete(Unit)
            owners.clear()
            applicationScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test fun translationFactoriesKeepBothVoicesWithoutReplacingTheOrdinaryPlaybackFactory() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val applicationScope = CoroutineScope(SupervisorJob() + dispatcher)
        val owners = ViewModelStore()
        try {
            val saved = context().getSharedPreferences(UUID.randomUUID().toString(), Context.MODE_PRIVATE)
            saved.edit().putString("backend", VoiceSpeechBackend.POCKET_CPU.name)
                .putStringSet("streaming_voices", setOf("POCKET=marius")).commit()
            val preferences = VoiceBackendPreferenceStore({ saved }, applicationScope)
            val settings = mockk<SettingRepository>()
            every { settings.observeProviderConnections() } returns MutableStateFlow(emptyList())
            val models = streamingModelFixture()
            val multilingual = mockk<LocalVoiceModelStore>(relaxed = true)
            every { models.state } returns MutableStateFlow(emptyMap())
            every { models.localStore(MediaPipeSpeechEngine.POCKET_MULTILINGUAL) } returns multilingual
            every { multilingual.state } returns MutableStateFlow(LocalVoiceModelState(LocalVoiceModelStatus.READY))
            every { multilingual.isInstalled() } returns true
            every { models.isReady(MediaPipeSpeechEngine.POCKET_MULTILINGUAL) } returns true
            every { models.acceleratorEnvironment } returns "translation-test"
            val model = VoiceBackendViewModel(context(), settings, preferences, dispatcher, createStreamingStore = { _, _ -> models })
            owners.put("voice", model)
            runCurrent()
            val original = model.state.value.factory
            val originalPreferences = saved.all.toMap()
            val english = model.translationFactory("en-GB", "azelma")
            val french = model.translationFactory("fr-CA", "estelle")
            assertEquals(VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU, english.selectedBackend)
            assertEquals(VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU, french.selectedBackend)
            assertEquals(english.residentIdentity, french.residentIdentity)
            assertNotEquals(english.identity, french.identity)
            assertTrue(english.identity.endsWith("voice=azelma"))
            assertTrue(french.identity.endsWith("voice=estelle"))
            val idleEngine = mockk<VoicePhraseEngine>(relaxed = true)
            english.prepareForPlayback(idleEngine)
            french.prepareForPlayback(idleEngine)
            verify(exactly = 1) { idleEngine.selectVoice("azelma") }
            verify(exactly = 1) { idleEngine.selectVoice("estelle") }
            assertTrue(runCatching { model.translationFactory("fr-FR", "azelma") }.exceptionOrNull() is IllegalArgumentException)
            assertSame(original, model.state.value.factory)
            assertEquals(VoiceSpeechBackend.POCKET_CPU, model.state.value.backend)
            assertEquals("marius", model.state.value.streamingVoiceId)
            assertEquals(originalPreferences, saved.all)
            coVerify(exactly = 0) { models.install(any()) }
            coVerify(exactly = 0) { models.installPack(any()) }
        } finally {
            owners.clear()
            applicationScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test fun translationRejectsTheEnglishOnlyPackAndInstallsMultilingualOnlyAfterAnExplicitAction() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val applicationScope = CoroutineScope(SupervisorJob() + dispatcher)
        val owners = ViewModelStore()
        try {
            val saved = context().getSharedPreferences(UUID.randomUUID().toString(), Context.MODE_PRIVATE)
            val preferences = VoiceBackendPreferenceStore({ saved }, applicationScope)
            val settings = mockk<SettingRepository>()
            every { settings.observeProviderConnections() } returns MutableStateFlow(emptyList())
            val models = streamingModelFixture()
            val portugal = models.portugal
            val multilingual = mockk<LocalVoiceModelStore>(relaxed = true)
            every { models.state } returns MutableStateFlow(emptyMap())
            every { models.localStore(MediaPipeSpeechEngine.POCKET_MULTILINGUAL) } returns multilingual
            every { multilingual.state } returns MutableStateFlow(LocalVoiceModelState(LocalVoiceModelStatus.NOT_INSTALLED))
            every { models.isReady(MediaPipeSpeechEngine.POCKET) } returns true
            every { models.isReady(MediaPipeSpeechEngine.POCKET_MULTILINGUAL) } returns false
            val model = VoiceBackendViewModel(context(), settings, preferences, dispatcher, createStreamingStore = { _, _ -> models })
            owners.put("voice", model)
            runCurrent()
            val original = model.state.value.factory
            val failure = runCatching { model.translationFactory("fr-FR", "estelle") }.exceptionOrNull()
            assertTrue(failure is java.io.IOException)
            assertTrue(failure?.message.orEmpty().contains("Install the Pocket Multilingual voice pack"))
            model.refreshTranslationModel()
            runCurrent()
            coVerify(exactly = 0) { models.install(any()) }
            coVerify(exactly = 0) { models.installPack(any()) }
            model.installPocketPortugal()
            runCurrent()
            coVerify(exactly = 1) { portugal.install() }
            coVerify(exactly = 0) { models.installPack(any()) }
            every { portugal.isInstalled() } returns true
            val regional = model.translationFactory("pt-PT", PocketPortugal.VOICE)
            assertEquals(VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU, regional.selectedBackend)
            assertTrue(regional.isReady())
            model.cancelPocketPortugal()
            verify(exactly = 1) { portugal.cancelInstall() }
            verify(exactly = 0) { models.cancelInstall(MediaPipeSpeechEngine.POCKET_MULTILINGUAL) }
            model.installTranslationModel()
            runCurrent()
            coVerify(exactly = 1) { models.installPack(MediaPipeSpeechEngine.POCKET_MULTILINGUAL) }
            coVerify(exactly = 0) { models.install(any()) }
            coVerify(exactly = 0) { models.installPack(MediaPipeSpeechEngine.POCKET) }
            model.cancelTranslationModel()
            verify(exactly = 1) { models.cancelInstall(MediaPipeSpeechEngine.POCKET_MULTILINGUAL) }
            assertSame(original, model.state.value.factory)
            assertEquals(VoiceSpeechBackend.POCKET_CPU, model.state.value.backend)
        } finally {
            owners.clear()
            applicationScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test fun compiledPocketRemovalRetiresTheCombinedInstallBeforeEitherPackIsDeleted() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val applicationScope = CoroutineScope(SupervisorJob() + dispatcher)
        val owners = ViewModelStore()
        val allowInstallReturn = CompletableDeferred<Unit>()
        try {
            val saved = context().getSharedPreferences(UUID.randomUUID().toString(), Context.MODE_PRIVATE)
            saved.edit().putString("backend", VoiceSpeechBackend.POCKET_GPU.name).commit()
            val preferences = VoiceBackendPreferenceStore({ saved }, applicationScope)
            val settings = mockk<SettingRepository>()
            every { settings.observeProviderConnections() } returns MutableStateFlow(emptyList())
            val speech = mockk<PocketCompiledSpeechModelStore>(relaxed = true)
            val captions = mockk<PocketCaptionModelStore>(relaxed = true)
            every { speech.state } returns MutableStateFlow(LocalVoiceModelState())
            every { captions.state } returns MutableStateFlow(LocalVoiceModelState())
            every { speech.isReady() } returns true
            coEvery { speech.install() } coAnswers { withContext(NonCancellable) { allowInstallReturn.await() } }
            val model = VoiceBackendViewModel(context(), settings, preferences, dispatcher, createCompiledPocketStore = { speech }, createPocketCaptionStore = { captions })
            owners.put("voice", model)
            runCurrent()
            model.installStreamingModel()
            runCurrent()
            coVerify(exactly = 1) { speech.install() }
            model.removeStreamingModel()
            runCurrent()
            assertTrue(model.state.value.removingCompiledPocket)
            coVerify(exactly = 0) { speech.remove() }
            coVerify(exactly = 0) { captions.remove() }
            model.installStreamingModel()
            runCurrent()
            coVerify(exactly = 1) { speech.install() }
            allowInstallReturn.complete(Unit)
            runCurrent()
            assertFalse(model.state.value.removingCompiledPocket)
            coVerify(exactly = 0) { captions.install() }
            coVerify(exactly = 1) { speech.remove() }
            coVerify(exactly = 1) { captions.remove() }
            verify(exactly = 1) { speech.cancelInstall() }
            verify(exactly = 1) { captions.cancelInstall() }
        } finally {
            allowInstallReturn.complete(Unit)
            owners.clear()
            applicationScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test fun compiledPocketSharesItsVerifiedPackAndKeepsItsOwnVoiceAcrossBackendChanges() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val applicationScope = CoroutineScope(SupervisorJob() + dispatcher)
        val owners = ViewModelStore()
        try {
            val saved = context().getSharedPreferences(UUID.randomUUID().toString(), Context.MODE_PRIVATE)
            val preferences = VoiceBackendPreferenceStore({ saved }, applicationScope)
            val settings = mockk<SettingRepository>()
            every { settings.observeProviderConnections() } returns MutableStateFlow(emptyList())
            val store = mockk<PocketCompiledSpeechModelStore>(relaxed = true)
            every { store.state } returns MutableStateFlow(LocalVoiceModelState())
            every { store.isReady() } returns false
            val captions = mockk<PocketCaptionModelStore>(relaxed = true)
            every { captions.state } returns MutableStateFlow(LocalVoiceModelState())
            every { captions.isReady() } returns false
            val model = VoiceBackendViewModel(context(), settings, preferences, dispatcher, createCompiledPocketStore = { store }, createPocketCaptionStore = { captions })
            owners.put("voice", model)
            runCurrent()
            assertEquals(VoiceSpeechBackend.POCKET_CPU, model.state.value.backend)
            model.selectBackend(VoiceSpeechBackend.POCKET_GPU)
            runCurrent()
            assertEquals(VoiceSpeechBackend.POCKET_GPU, model.state.value.factory.selectedBackend)
            assertFalse(model.state.value.factory.requiresKokoroAssets)
            assertFalse(model.state.value.factory.isReady())
            assertFalse(model.state.value.backend.usesKokoroVoices)
            model.selectStreamingVoice("mary")
            runCurrent()
            assertEquals("mary", model.state.value.streamingVoiceId)
            model.configureSpeech(KokoroVoice.HEART, 1.25f, synthesis = VoiceSynthesisPreferences("fr"))
            runCurrent()
            assertEquals("en-US", model.state.value.synthesisProfile(VoiceSynthesisPreferences("fr")).tag)
            assertEquals(VoiceSpeechBackend.POCKET_GPU, model.state.value.backend)
            model.selectBackend(VoiceSpeechBackend.POCKET_CPU)
            runCurrent()
            assertEquals("alba", model.state.value.streamingVoiceId)
            model.selectBackend(VoiceSpeechBackend.POCKET_NPU)
            runCurrent()
            assertEquals("mary", model.state.value.streamingVoiceId)
            model.selectStreamingVoice("estelle")
            runCurrent()
            assertEquals("mary", model.state.value.streamingVoiceId)
            coVerify(exactly = 1) { store.refresh() }
            coVerify(exactly = 1) { captions.refresh() }
            coVerify(exactly = 0) { store.install() }
            coVerify(exactly = 0) { captions.install() }
            model.installStreamingModel()
            runCurrent()
            coVerify(exactly = 1) { store.install() }
            coVerify(exactly = 0) { captions.install() }
            every { store.isReady() } returns true
            model.installStreamingModel()
            runCurrent()
            coVerify(exactly = 2) { store.install() }
            coVerify(exactly = 1) { captions.install() }
            model.cancelStreamingInstall()
            verify(exactly = 1) { store.cancelInstall() }
            verify(exactly = 1) { captions.cancelInstall() }
            model.removeStreamingModel()
            runCurrent()
            coVerify(exactly = 1) { store.remove() }
            coVerify(exactly = 1) { captions.remove() }
            val restored = VoiceBackendPreferenceStore({ saved }, applicationScope)
            runCurrent()
            assertEquals(VoiceSpeechBackend.POCKET_NPU, restored.state.value?.value?.backend)
            assertEquals("mary", restored.state.value?.value?.compiledPocketVoiceId)
        } finally {
            owners.clear()
            applicationScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test fun pocketDefaultDoesNotReplaceAnExplicitSavedEngine() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            for (backend in listOf(VoiceSpeechBackend.CPU, VoiceSpeechBackend.LITERT_KOKORO_CPU, VoiceSpeechBackend.POCKET_GPU)) {
                val saved = context().getSharedPreferences(UUID.randomUUID().toString(), Context.MODE_PRIVATE)
                saved.edit().putString("backend", backend.name).putString("compiled_pocket_voice", "invalid").commit()
                val preferences = VoiceBackendPreferenceStore({ saved }, scope)
                runCurrent()
                assertEquals(backend, preferences.state.value?.value?.backend)
                assertEquals("alba", preferences.state.value?.value?.compiledPocketVoiceId)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test fun streamingSelectionKeepsItsModelAndRateIdentityWithoutNativeKokoroAssets() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val applicationScope = CoroutineScope(SupervisorJob() + dispatcher)
        val owners = ViewModelStore()
        try {
            val saved = context().getSharedPreferences(UUID.randomUUID().toString(), Context.MODE_PRIVATE)
            val preferences = VoiceBackendPreferenceStore({ saved }, applicationScope)
            val settings = mockk<SettingRepository>()
            every { settings.observeProviderConnections() } returns MutableStateFlow(emptyList())
            val model = VoiceBackendViewModel(context(), settings, preferences, dispatcher)
            owners.put("voice", model)
            assertFalse(model.state.value.factory.isReady())
            runCurrent()
            val defaultFactory = model.state.value.factory
            assertEquals(VoiceSpeechBackend.POCKET_CPU, model.state.value.backend)
            assertEquals(VoiceSpeechBackend.POCKET_CPU, defaultFactory.selectedBackend)
            assertFalse(defaultFactory.requiresKokoroAssets)
            model.configureSpeech(KokoroVoice.HEART, 1f)
            runCurrent()
            assertSame(defaultFactory, model.state.value.factory)
            model.selectBackend(VoiceSpeechBackend.LITERT_KOKORO_GPU)
            runCurrent()
            val original = model.state.value.factory
            assertTrue(model.state.value.loaded)
            assertFalse(original.requiresKokoroAssets)
            assertEquals(VoiceSpeechBackend.LITERT_KOKORO_GPU, original.selectedBackend)
            assertTrue(original.identity.contains(MediaPipeSpeechCatalog.model(MediaPipeSpeechEngine.KOKORO).sha256))
            assertTrue(model.state.value.status.contains("does not report"))
            model.configureSpeech(KokoroVoice.EMMA, 1.25f)
            runCurrent()
            assertNotEquals(original.identity, model.state.value.factory.identity)
            assertEquals("bf_emma", KokoroVoice.EMMA.streamingVoiceId)
            val emma = model.state.value.factory
            model.configureSpeech(KokoroVoice.HEART, 1.25f)
            runCurrent()
            assertEquals(emma.residentIdentity, model.state.value.factory.residentIdentity)
            assertNotEquals(emma.identity, model.state.value.factory.identity)
            model.configureSpeech(KokoroVoice.HEART, 1.25f, MediaPipeKokoroBucket.TOKENS_64, false)
            runCurrent()
            val experiment = model.state.value.factory as MediaPipeVoicePhraseEngineFactory
            assertEquals(64, experiment.effectiveTargetBucket)
            assertFalse(experiment.incrementalInput)
            assertEquals(VoiceSpeechBackend.LITERT_KOKORO_GPU, preferences.state.value?.value?.backend)
            model.selectBackend(VoiceSpeechBackend.LITERT_KOKORO_NPU)
            runCurrent()
            val npuFactory = model.state.value.factory
            assertEquals(VoiceSpeechBackend.LITERT_KOKORO_NPU, npuFactory.selectedBackend)
            assertTrue(npuFactory.identity.contains(MediaPipeSpeechCatalog.model(MediaPipeSpeechEngine.KOKORO).sha256))
            assertFalse(npuFactory.requiresKokoroAssets)
            model.selectBackend(VoiceSpeechBackend.PHONON_CPU)
            runCurrent()
            assertTrue(model.state.value.factory.identity.contains(MediaPipeSpeechCatalog.model(MediaPipeSpeechEngine.PHONON).sha256))
            assertFalse(model.state.value.factory.requiresKokoroAssets)
            assertFalse(model.state.value.backend.supportsCpuThreadCalibration)
            val japanese = VoiceSynthesisPreferences("ja").selectVoice("jf_nezumi")
            model.configureSpeech(KokoroVoice.HEART, 1f, synthesis = japanese)
            runCurrent()
            assertEquals(VoiceSpeechBackend.PHONON_CPU, model.state.value.backend)
            assertTrue(model.state.value.factory.identity.endsWith("voice=freya"))
            assertEquals("en-US", model.state.value.synthesisProfile(japanese).tag)
            assertEquals(VoiceSpeechBackend.PHONON_CPU, preferences.state.value?.value?.backend)
            model.configureSpeech(KokoroVoice.HEART, 1f, synthesis = japanese.selectLanguage("en-US"))
            runCurrent()
            assertEquals(VoiceSpeechBackend.PHONON_CPU, model.state.value.backend)
        } finally {
            owners.clear()
            applicationScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test fun npuPreparationWaitsForTheSharedPackAndCancelsOnlyItsOwnRequest() = runTest {
        org.robolectric.util.ReflectionHelpers.setStaticField(android.os.Build::class.java, "SOC_MODEL", "SM8750")
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val owners = ViewModelStore()
        try {
            val saved = context().getSharedPreferences(UUID.randomUUID().toString(), Context.MODE_PRIVATE)
            saved.edit().putString("backend", VoiceSpeechBackend.LITERT_KOKORO_SM8750.name).commit()
            val preferences = VoiceBackendPreferenceStore({ saved }, scope)
            val settings = mockk<SettingRepository>()
            every { settings.observeProviderConnections() } returns MutableStateFlow(emptyList())

            val npu = MediaPipeSpeechEngine.KOKORO_SM8750
            val standard = MediaPipeSpeechEngine.KOKORO
            val base = mockk<LocalVoiceModelStore>()
            val transfer = MutableStateFlow(LocalVoiceModelState(LocalVoiceModelStatus.DOWNLOADING))
            val modelStore = streamingModelFixture()
            every { modelStore.state } returns MutableStateFlow(mapOf(standard to transfer.value))
            every { modelStore.localStore(standard) } returns base
            every { base.state } returns transfer
            coEvery { base.install(waitForOwner = true, sourceOverride = any()) } coAnswers { kotlinx.coroutines.awaitCancellation() }
            val model = VoiceBackendViewModel(context(), settings, preferences, dispatcher) { _, _ -> modelStore }
            owners.put("voice", model)
            runCurrent()
            assertFalse(model.state.value.preparingNpuBase)
            model.installStreamingModel()
            runCurrent()
            assertTrue(model.state.value.preparingNpuBase)
            model.cancelStreamingInstall()
            runCurrent()
            assertFalse(model.state.value.preparingNpuBase)
            verify(exactly = 0) { modelStore.cancelInstall(any()) }
            verify(exactly = 0) { base.cancelInstall() }
            coVerify(exactly = 0) { modelStore.install(npu) }
            coVerify(exactly = 0) { modelStore.installPack(npu) }

            coEvery { base.install(waitForOwner = true, sourceOverride = any()) } returns Unit
            transfer.value = LocalVoiceModelState(LocalVoiceModelStatus.FAILED, message = "No free space")
            model.installStreamingModel()
            runCurrent()
            assertEquals("No free space", model.state.value.npuBaseError)
            coVerify(exactly = 0) { modelStore.install(npu) }
            coVerify(exactly = 0) { modelStore.installPack(npu) }

            transfer.value = LocalVoiceModelState(LocalVoiceModelStatus.READY)
            model.installStreamingModel()
            runCurrent()
            assertEquals(null, model.state.value.npuBaseError)
            coVerify(exactly = 1) { modelStore.installPack(npu) }
            coVerify(exactly = 0) { modelStore.install(npu) }
        } finally {
            owners.clear()
            scope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test fun nativeMultilingualFallbackRetainsStreamingPacksAndTheirOwnVoiceLocales() {
        val japanese = VoiceSynthesisPreferences("ja").selectVoice("jf_nezumi")
        assertEquals(VoiceSpeechBackend.LITERT_KOKORO_GPU, VoiceSpeechBackend.QNN_GPU.forSynthesis(japanese))
        assertEquals(VoiceSpeechBackend.LITERT_KOKORO_NPU, VoiceSpeechBackend.QNN_HTP.forSynthesis(japanese.selectLanguage("fr-CA")))
        assertEquals(VoiceSpeechBackend.PHONON_CPU, VoiceSpeechBackend.PHONON_CPU.forSynthesis(japanese))
        assertEquals(VoiceSpeechBackend.POCKET_CPU, VoiceSpeechBackend.POCKET_CPU.forSynthesis(japanese))
        assertEquals("en-US", VoiceBackendSettings(backend = VoiceSpeechBackend.POCKET_CPU).synthesisProfile(japanese).tag)
        assertEquals(VoiceSpeechBackend.LITERT_KOKORO_CPU, VoiceSpeechBackend.GATEWAY_CUDA.forSynthesis(japanese))
        assertEquals(VoiceSpeechBackend.LITERT_KOKORO_GPU, VoiceSpeechBackend.LITERT_KOKORO_GPU.forSynthesis(japanese))
        assertEquals(VoiceSpeechBackend.AUTO, VoiceSpeechBackend.AUTO.forSynthesis(japanese.selectLanguage("en-US")))
    }

    @Test fun streamingEnginesHaveExplicitBackendAndVoiceMappings() {
        assertEquals(MediaPipeSpeechEngine.KOKORO, VoiceSpeechBackend.LITERT_KOKORO_CPU.streamingEngine())
        assertEquals(MediaPipeSpeechEngine.KOKORO, VoiceSpeechBackend.LITERT_KOKORO_GPU.streamingEngine())
        assertEquals(MediaPipeSpeechEngine.PHONON, VoiceSpeechBackend.PHONON_CPU.streamingEngine())
        assertEquals(MediaPipeSpeechEngine.POCKET, VoiceSpeechBackend.POCKET_CPU.streamingEngine())
        assertEquals(MediaPipeSpeechEngine.POCKET_MULTILINGUAL, VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU.streamingEngine())
        assertEquals(null, VoiceSpeechBackend.CPU.streamingEngine())
        assertEquals(null, VoiceSpeechBackend.GATEWAY_CUDA.streamingEngine())
        assertEquals("af_heart", KokoroVoice.HEART.streamingVoiceId)
        assertEquals("am_adam", KokoroVoice.ADAM.streamingVoiceId)
    }

    @Test fun streamingVoiceSelectionSurvivesEngineSwitchAndPreferenceReload() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val applicationScope = CoroutineScope(SupervisorJob() + dispatcher)
        val owners = ViewModelStore()
        try {
            val saved = context().getSharedPreferences(UUID.randomUUID().toString(), Context.MODE_PRIVATE)
            val preferences = VoiceBackendPreferenceStore({ saved }, applicationScope)
            val settings = mockk<SettingRepository>()
            every { settings.observeProviderConnections() } returns MutableStateFlow(emptyList())
            val model = VoiceBackendViewModel(context(), settings, preferences, dispatcher)
            owners.put("voice", model)
            runCurrent()
            model.selectBackend(VoiceSpeechBackend.POCKET_CPU)
            runCurrent()
            val alba = model.state.value.factory
            model.selectStreamingVoice("marius")
            runCurrent()
            assertEquals("marius", model.state.value.streamingVoiceId)
            assertTrue(model.state.value.factory.identity.endsWith("voice=marius"))
            assertEquals(alba.residentIdentity, model.state.value.factory.residentIdentity)
            model.selectStreamingVoice("rafael")
            runCurrent()
            assertEquals("marius", model.state.value.streamingVoiceId)
            model.selectBackend(VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU)
            runCurrent()
            model.selectStreamingVoice("rafael")
            runCurrent()
            assertEquals("pt-BR", model.state.value.synthesisProfile(VoiceSynthesisPreferences()).tag)
            assertTrue(model.state.value.factory.identity.endsWith("voice=rafael"))
            model.selectBackend(VoiceSpeechBackend.POCKET_CPU)
            runCurrent()
            assertEquals("marius", model.state.value.streamingVoiceId)
            val restored = VoiceBackendPreferenceStore({ saved }, applicationScope)
            runCurrent()
            assertEquals("marius", restored.state.value?.value?.streamingVoice(MediaPipeSpeechEngine.POCKET))
            assertEquals("rafael", restored.state.value?.value?.streamingVoice(MediaPipeSpeechEngine.POCKET_MULTILINGUAL))
        } finally {
            owners.clear()
            applicationScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test fun voiceAndRateChangesReplaceOnlyTheMatchingQualificationIdentity() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val applicationScope = CoroutineScope(SupervisorJob() + dispatcher)
        val owners = ViewModelStore()
        try {
            val saved = context().getSharedPreferences(UUID.randomUUID().toString(), Context.MODE_PRIVATE)
            saved.edit().putString("backend", VoiceSpeechBackend.CPU.name).commit()
            val preferences = VoiceBackendPreferenceStore({ saved }, applicationScope)
            val settings = mockk<SettingRepository>()
            every { settings.observeProviderConnections() } returns MutableStateFlow(emptyList())
            val model = VoiceBackendViewModel(context(), settings, preferences, dispatcher)
            owners.put("voice", model)
            runCurrent()
            assertEquals(VoiceSpeechBackend.CPU, model.state.value.backend)
            val original = model.state.value.factory
            model.configureSpeech(KokoroVoice.HEART, 1.25f)
            runCurrent()
            val rate = model.state.value.factory
            assertNotEquals(original.identity, rate.identity)
            model.configureSpeech(KokoroVoice.HEART, 1.25f)
            runCurrent()
            assertSame(rate, model.state.value.factory)
            model.configureSpeech(KokoroVoice.EMMA, 1.25f)
            runCurrent()
            assertNotEquals(rate.identity, model.state.value.factory.identity)
            assertTrue(model.state.value.loaded)
            val compact = model.state.value.factory
            model.configureSpeech(KokoroVoice.EMMA, 1.25f, modelVariant = KokoroModelVariant.ORIGINAL_FP32)
            runCurrent()
            assertNotEquals(compact.identity, model.state.value.factory.identity)
            assertTrue(model.state.value.factory.identity.contains(KokoroModelVariant.ORIGINAL_FP32.modelSha256))
        } finally {
            owners.clear()
            applicationScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test fun initialPreferenceAndCatalogFailuresShowErrorsWithoutPermanentlyGatingStreamingSpeech() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val applicationScope = CoroutineScope(SupervisorJob() + dispatcher)
        val owners = ViewModelStore()
        try {
            val preferences = VoiceBackendPreferenceStore({ error("Read failed") }, applicationScope)
            val settings = mockk<SettingRepository>()
            every { settings.observeProviderConnections() } returns flow { error("Database unavailable") }
            val model = VoiceBackendViewModel(context(), settings, preferences, dispatcher)
            owners.put("voice", model)
            runCurrent()
            assertTrue(model.state.value.loaded)
            assertEquals(VoiceSpeechBackend.POCKET_CPU, model.state.value.backend)
            assertTrue(model.state.value.status.contains("could not be read"))
            assertTrue(model.state.value.status.contains("connections could not be loaded"))
        } finally {
            owners.clear()
            applicationScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test fun retiredGatewayLookupCannotDisableOrReplaceTheNewConnection() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val applicationScope = CoroutineScope(SupervisorJob() + dispatcher)
        val owners = ViewModelStore()
        val oldLookup = CompletableDeferred<ProviderConnection>()
        try {
            val saved = context().getSharedPreferences(UUID.randomUUID().toString(), Context.MODE_PRIVATE)
            saved.edit().putString("backend", "GATEWAY_CUDA").putString("gateway_uid", "pc").commit()
            val preferences = VoiceBackendPreferenceStore({ saved }, applicationScope)
            val old = ProviderConnection(uid = "pc", name = "Old PC", compatibleType = ClientType.LLAMA, apiUrl = "https://old.example/v1")
            val replacement = old.copy(name = "New PC", apiUrl = "https://new.example/v1")
            val connections = MutableStateFlow(listOf(old))
            val settings = mockk<SettingRepository>()
            every { settings.observeProviderConnections() } returns connections
            var lookups = 0
            coEvery { settings.getProviderConnection("pc") } coAnswers {
                if (++lookups == 1) withContext(NonCancellable) { oldLookup.await() } else replacement
            }
            coEvery { settings.getProviderCredentials("pc") } returns null
            val model = VoiceBackendViewModel(context(), settings, preferences, dispatcher)
            owners.put("voice", model)
            runCurrent()
            assertFalse(model.state.value.loaded)
            connections.value = listOf(replacement)
            runCurrent()
            assertTrue(model.state.value.loaded)
            val factory = model.state.value.factory
            assertTrue(model.state.value.status.contains("New PC"))
            oldLookup.complete(old)
            runCurrent()
            assertTrue(model.state.value.loaded)
            assertSame(factory, model.state.value.factory)
            assertTrue(model.state.value.status.contains("New PC"))
            connections.value = listOf(replacement, old.copy(uid = "unrelated"))
            runCurrent()
            assertSame(factory, model.state.value.factory)
        } finally {
            oldLookup.complete(ProviderConnection(name = "Retired", compatibleType = ClientType.LLAMA))
            owners.clear()
            applicationScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test fun selectingBackendPersistsEvenWhenNavigationClosesBeforeTheWriterRuns() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val applicationScope = CoroutineScope(SupervisorJob() + dispatcher)
        val owners = ViewModelStore()
        try {
            val saved = context().getSharedPreferences(UUID.randomUUID().toString(), Context.MODE_PRIVATE)
            val preferences = VoiceBackendPreferenceStore({ saved }, applicationScope)
            val settings = mockk<SettingRepository>()
            every { settings.observeProviderConnections() } returns MutableStateFlow(emptyList())
            coEvery { settings.getProviderConnection(any()) } returns null
            val model = VoiceBackendViewModel(context(), settings, preferences, dispatcher)
            owners.put("voice", model)
            runCurrent()
            assertTrue(model.state.value.loaded)
            model.selectBackend(VoiceSpeechBackend.GATEWAY_CUDA)
            owners.clear()
            runCurrent()
            assertEquals("GATEWAY_CUDA", saved.getString("backend", null))
            assertEquals(VoiceSpeechBackend.GATEWAY_CUDA, preferences.state.value?.value?.backend)
        } finally {
            owners.clear()
            applicationScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test fun selectingAutoReusesMeasurementsAndOnlyCompareRequestsCalibration() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val owners = ViewModelStore()
        try {
            val context = context()
            val preferences = context.getSharedPreferences(UUID.randomUUID().toString(), Context.MODE_PRIVATE)
            val settings = mockk<SettingRepository>()
            every { settings.observeProviderConnections() } returns MutableStateFlow(emptyList())
            val model = VoiceBackendViewModel(context, settings, VoiceBackendPreferenceStore({ preferences }, scope), dispatcher)
            owners.put("voice", model)
            runCurrent()
            val capabilities = VoiceBackendCapabilityStore(context)
            val revision = capabilities.revision()

            model.selectBackend(VoiceSpeechBackend.AUTO)
            runCurrent()
            assertEquals(revision, capabilities.revision())
            assertEquals(30_000L, model.state.value.factory.preparationTimeoutMs)

            model.recheckBackend()
            runCurrent()
            assertEquals(revision + 1, capabilities.revision())
            assertEquals(360_000L, model.state.value.factory.preparationTimeoutMs)
        } finally {
            owners.clear()
            scope.cancel()
            Dispatchers.resetMain()
        }
    }

    private fun streamingModelFixture(): MediaPipeSpeechModelStore {
        val models = mockk<MediaPipeSpeechModelStore>(relaxed = true)
        val portugal = mockk<LocalVoiceModelStore>(relaxed = true)
        every { portugal.state } returns MutableStateFlow(LocalVoiceModelState())
        every { models.portugal } returns portugal
        coEvery { models.installPack(any()) } returns Unit
        return models
    }

    private fun context() = ApplicationProvider.getApplicationContext<Application>()
}
