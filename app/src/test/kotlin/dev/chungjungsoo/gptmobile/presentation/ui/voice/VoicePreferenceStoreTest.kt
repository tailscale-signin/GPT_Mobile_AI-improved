package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.app.Application
import android.app.job.JobScheduler
import android.content.Context
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.Operation
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.google.common.util.concurrent.ListenableFuture
import dev.chungjungsoo.gptmobile.data.voice.KokoroModelVariant
import dev.chungjungsoo.gptmobile.data.voice.KokoroOutput
import dev.chungjungsoo.gptmobile.data.voice.KokoroVoice
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStore
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeKokoroBucket
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechCatalog
import dev.chungjungsoo.gptmobile.data.voice.VoiceCpuSchedulingPolicy
import dev.chungjungsoo.gptmobile.data.voice.VoicePauseDuration
import dev.chungjungsoo.gptmobile.data.voice.VoicePerformanceMode
import dev.chungjungsoo.gptmobile.data.voice.VoicePronunciationLocales
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionBackend
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechBackend
import dev.chungjungsoo.gptmobile.data.voice.VoiceSynthesisPreferences
import dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationPair
import dev.chungjungsoo.gptmobile.data.voice.createKokoroVoiceOutput
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class VoicePreferenceStoreTest {
    @Test fun translationPlaybackAndOnboardingAreIndependentOfOrdinaryReplies() = runTest {
        val saved = ApplicationProvider.getApplicationContext<Application>().getSharedPreferences("translation-display", Context.MODE_PRIVATE)
        saved.edit().clear().commit()
        val store = VoicePreferenceStore({ saved }, backgroundScope)
        runCurrent()
        val pair = VoiceTranslationPair(baseRate = 0.75f, translationRate = 1.25f, handsFree = true, setupComplete = true, readAloud = false)
        store.save(requireNotNull(store.preferences.value).copy(translationPair = pair, spokenReplies = true))
        runCurrent()
        val restored = readVoicePreferences(saved.all)
        assertEquals(pair, restored.translationPair)
        assertTrue(restored.spokenReplies)
        assertEquals(1f, readVoicePreferences(mapOf("translation_base_rate" to Float.NaN)).translationPair.rateFor("en-US", 1f), 0f)
    }

    @Test fun introductionProgressSurvivesPreferenceWritesAndKeepsLanguageVoiceAndCaptionChoices() = runTest {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val saved = context.getSharedPreferences("voice-introduction-progress", Context.MODE_PRIVATE)
        saved.edit().clear().commit()
        val store = VoicePreferenceStore({ saved }, backgroundScope)
        runCurrent()
        val first = requireNotNull(store.preferences.value)
        assertEquals(VoiceIntroductionPage.SETUP, first.introduction.page)
        val personalized = first.copy(
            introduction = first.introduction.show(VoiceIntroductionPage.PERSONALIZE),
            language = "fr-CA",
            captions = false,
            rate = .9f,
            synthesis = VoiceSynthesisPreferences("fr", mapOf("fr" to "ff_siwis"))
        )
        store.save(personalized)
        runCurrent()
        val restored = VoicePreferenceStore({ saved }, backgroundScope)
        runCurrent()
        val current = requireNotNull(restored.preferences.value)
        assertEquals(personalized.introduction, current.introduction)
        assertEquals(personalized.language, current.language)
        assertEquals(personalized.synthesis, current.synthesis)
        assertFalse(current.captions)
        assertEquals(.9f, current.rate)
        restored.save(current.copy(introduction = current.introduction.finish()))
        runCurrent()
        assertTrue(readVoicePreferences(saved.all).introduction.completed)
        assertEquals(VoiceIntroductionPage.READY, readVoicePreferences(saved.all).introduction.page)
    }

    @Test fun existingVoiceSettingsMigrateWithoutShowingIntroductionOrChangingTheSelectedSetup() {
        val restored = readVoicePreferences(mapOf("language" to "en-CA", "voice_setup_selection" to "EXISTING", "captions" to false, "rate" to 1.25f))
        assertTrue(restored.introduction.completed)
        assertEquals(VoiceIntroductionPage.READY, restored.introduction.page)
        assertEquals(VoiceSetupSelection.EXISTING, restored.setupSelection)
        assertEquals("en-CA", restored.language)
        assertEquals(1.25f, restored.rate)
        assertFalse(restored.captions)
    }

    @Test fun microphoneCuesDefaultOnAndKeepSavedOptOuts() {
        assertTrue(readVoicePreferences(emptyMap<String, Any>()).buttonSounds)
        assertTrue(readVoicePreferences(mapOf("captions" to true)).buttonSounds)
        assertFalse(readVoicePreferences(mapOf("button_sounds" to false)).buttonSounds)
        assertTrue(readVoicePreferences(mapOf("button_sounds" to true)).buttonSounds)
    }

    @Test fun translationRestoresTheTargetIndependentlyOfTheMicrophoneLanguage() {
        assertFalse(readVoicePreferences(mapOf("synthesis_language" to "fr")).translationMode)
        val saved = readVoicePreferences(mapOf("language" to "en-CA", "synthesis_language" to "pt-BR", "translation_mode" to true))
        assertTrue(saved.translationMode)
        assertEquals("en-CA", saved.language)
        assertEquals("pt-BR", saved.synthesis.language)
        assertTrue(saved.synthesis.voiceId in saved.synthesis.profile.voices)
        assertEquals(VoiceTranslationPair(translationLanguage = "pt-BR", translationVoiceId = "rafael"), saved.translationPair)
    }

    @Test fun translationPairDefaultsStayEnglishAndFrenchIndependentlyOfRecognitionAndReply() {
        val fresh = readVoicePreferences(mapOf("language" to "de-DE"))
        assertEquals(VoiceTranslationPair(), fresh.translationPair)
        assertEquals("de-DE", fresh.language)
        val english = readVoicePreferences(mapOf("synthesis_language" to "en-GB", "translation_mode" to true))
        assertTrue(english.translationMode)
        assertEquals(VoiceTranslationPair(), english.translationPair)
    }

    @Test fun unsupportedLegacyTranslationRequiresSetupWithoutChangingItsOrdinaryReplyLanguage() {
        val saved = readVoicePreferences(mapOf("synthesis_language" to "ja", "translation_mode" to true))
        assertFalse(saved.translationMode)
        assertEquals("ja", saved.synthesis.language)
        assertTrue(saved.translationSetupNotice.orEmpty().contains("Choose two supported languages"))
        assertEquals(VoiceTranslationPair(), saved.translationPair)
    }

    @Test fun corruptTranslationFieldsCannotSelectAnotherLanguageVoiceOrAnUnrelatedSource() {
        val saved = readVoicePreferences(
            mapOf(
                "translation_mode" to true,
                "translation_base_language" to "fr-CA",
                "translation_target_language" to "en-GB",
                "translation_base_voice" to "azelma",
                "translation_target_voice" to "estelle",
                "translation_source_language" to "de-DE"
            )
        )
        assertEquals(VoiceTranslationPair("fr-FR", "en-US", "estelle", "azelma"), saved.translationPair)
        assertTrue(saved.translationPair.validated() != null)
        val malformed = readVoicePreferences(mapOf("translation_base_language" to 3, "translation_target_voice" to setOf("estelle")))
        assertEquals(VoiceTranslationPair(), malformed.translationPair)
    }

    @Test fun translationPairAndEachVoiceSurvivePreferenceWritesWithoutChangingNormalSpeech() = runTest {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val saved = context.getSharedPreferences("voice-translation-pair-test", Context.MODE_PRIVATE)
        saved.edit().clear().commit()
        val store = VoicePreferenceStore({ saved }, backgroundScope)
        runCurrent()
        val original = VoicePreferences(
            language = "en-CA",
            synthesis = VoiceSynthesisPreferences("ja", mapOf("ja" to "jf_nezumi")),
            translationMode = true,
            translationPair = VoiceTranslationPair(baseVoiceId = "eponine", sourceLanguage = "fr-FR")
        )
        store.save(original)
        runCurrent()
        val first = readVoicePreferences(saved.all)
        assertEquals(original.translationPair, first.translationPair)
        assertEquals(original.synthesis, first.synthesis)
        assertEquals("en-CA", first.language)
        store.save(first.copy(translationPair = first.translationPair.copy(sourceLanguage = "en-US")))
        runCurrent()
        val second = readVoicePreferences(saved.all)
        assertEquals("eponine", second.translationPair.baseVoiceId)
        assertEquals("estelle", second.translationPair.translationVoiceId)
        assertEquals("en-US", second.translationPair.sourceLanguage)
        assertEquals(original.synthesis, second.synthesis)
        store.save(second.copy(translationPair = second.translationPair.copy(sourceLanguage = null)))
        runCurrent()
        assertNull(readVoicePreferences(saved.all).translationPair.sourceLanguage)
        assertFalse(saved.contains("translation_source_language"))
        assertNull(store.saveError.value)
    }

    @Test fun legacyStreamingTargetMigratesOnceAndCannotReplaceAnExplicitSavedPair() = runTest {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val saved = context.getSharedPreferences("voice-legacy-translation-target-test", Context.MODE_PRIVATE)
        saved.edit().clear().putString("synthesis_language", "en-US").putBoolean("translation_mode", true).commit()
        val store = VoicePreferenceStore({ saved }, backgroundScope, legacyReplyLanguage = {
            legacyStreamingReplyLanguage(mapOf("backend" to VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU.name, "streaming_voices" to setOf("POCKET_MULTILINGUAL=rafael")))
        })
        runCurrent()
        val migrated = requireNotNull(store.preferences.value)
        assertEquals("pt-BR", migrated.translationPair.translationLanguage)
        assertEquals("rafael", migrated.translationPair.translationVoiceId)
        assertEquals("en-US", migrated.synthesis.language)
        assertEquals("pt-BR", migrated.replyLanguage)
        assertFalse(migrated.replyLanguageExplicit)
        // Hydration confirms the active backend's language independently of the already migrated pair.
        store.save(migrated.copy(replyLanguageExplicit = true))
        runCurrent()
        var legacyReads = 0
        val restored = VoicePreferenceStore({ saved }, backgroundScope, legacyReplyLanguage = {
            legacyReads++
            "fr-FR"
        })
        runCurrent()
        assertEquals(0, legacyReads)
        assertEquals(migrated.translationPair, restored.preferences.value?.translationPair)
        assertEquals("pt-BR", restored.preferences.value?.replyLanguage)
        assertTrue(restored.preferences.value?.replyLanguageExplicit == true)
        assertNull(restored.saveError.value)
    }

    @Test fun spokenAcknowledgmentsDefaultOnAndRestoreAnExplicitOptOut() {
        assertTrue(readVoiceTuningPreferences(emptyMap<String, Any>()).spokenAcknowledgments)
        assertFalse(readVoiceTuningPreferences(mapOf("spoken_acknowledgments" to false)).spokenAcknowledgments)
    }

    @Test fun restoreAndEditDictionariesIndependentlyAcrossLanguages() {
        val tuning = readVoiceTuningPreferences(
            mapOf(
                "pronunciation_overrides" to """{"Paris":"pair iss"}""",
                "localized_pronunciations" to """{"fr":{"Paris":"pa ri","Québec":"ké-bèk"},"es":{"Sr.":"señor"}}"""
            )
        )
        assertEquals("pair iss", tuning.dictionary("en")["Paris"])
        assertEquals("ké-bèk", tuning.dictionary("fr")["Québec"])
        val edited = tuning.withDictionary("fr", emptyMap())
        assertEquals(emptyMap<String, String>(), edited.dictionary("fr"))
        assertEquals("señor", edited.dictionary("es")["Sr."])
        assertEquals(tuning.pronunciation, edited.pronunciation)
    }

    @Test fun regionalPreferenceRestoresSharedAndSpecificEntriesWithoutAcceptingAnotherLanguage() {
        val saved = mapOf(
            "localized_pronunciations" to """{"pt":{"São":"são"},"pt-PT-azores":{"Melo":"mê lo"},"fr-CA":{"Élodie":"é lo die"}}""",
            "pronunciation_locales" to """{"pt":"pt-PT-azores","fr":"pt-BR"}"""
        )
        val restored = readVoiceTuningPreferences(saved)
        assertEquals(VoicePronunciationLocales.AZORES, restored.pronunciationLanguage("pt-BR"))
        assertEquals(mapOf("São" to "são", "Melo" to "mê lo"), restored.dictionary("pt"))
        assertEquals("fr", restored.pronunciationLanguage("fr-CA"))
        assertTrue(restored.dictionary("fr").isEmpty())
        assertEquals(mapOf("Élodie" to "é lo die"), restored.localizedPronunciations["fr-CA"])
    }

    @Test fun originalWeightsAreTheFreshNativeDefaultAndOlderPreferencesKeepTheirPack() {
        assertEquals(KokoroModelVariant.ORIGINAL_FP32, readVoicePreferences(emptyMap<String, Any>()).nativeModelVariant)
        assertEquals(KokoroModelVariant.INT8, readVoicePreferences(mapOf("captions" to true)).nativeModelVariant)
    }

    @Test
    fun durableWorkManagerStatesRestoreVisibleInstallPhase() {
        val install = dev.chungjungsoo.gptmobile.data.voice.VoicePluginInstall
        assertEquals("QUEUED", install.phaseForWorkStates(listOf(WorkInfo.State.ENQUEUED)))
        assertEquals("QUEUED", install.phaseForWorkStates(listOf(WorkInfo.State.BLOCKED)))
        assertEquals("RUNNING", install.phaseForWorkStates(listOf(WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING)))
        assertNull(install.phaseForWorkStates(listOf(WorkInfo.State.SUCCEEDED)))
    }

    @Test fun bundleDownloadShowsQueuedStateAndKeepsOneDurableJob() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        if (runCatching { androidx.work.WorkManager.getInstance(context) }.isFailure) {
            androidx.work.WorkManager.initialize(context, androidx.work.Configuration.Builder().build())
        }
        val scheduler = context.getSystemService(android.app.job.JobScheduler::class.java)
        dev.chungjungsoo.gptmobile.data.voice.VoicePluginInstall.cancel(context)
        try {
            dev.chungjungsoo.gptmobile.data.voice.VoicePluginInstall.start(context)
            assertEquals("QUEUED", dev.chungjungsoo.gptmobile.data.voice.VoicePluginInstall.state.value.phase)
            dev.chungjungsoo.gptmobile.data.voice.VoicePluginInstall.start(context)
            assertEquals(1, scheduler.allPendingJobs.count { it.id == dev.chungjungsoo.gptmobile.data.voice.VoicePluginInstall.JOB_ID })
            val request = requireNotNull(requireNotNull(scheduler.getPendingJob(dev.chungjungsoo.gptmobile.data.voice.VoicePluginInstall.JOB_ID)).requiredNetwork)
            assertTrue(request.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
            assertFalse(request.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))
        } finally {
            dev.chungjungsoo.gptmobile.data.voice.VoicePluginInstall.cancel(context)
        }
        assertEquals("CANCELLED", dev.chungjungsoo.gptmobile.data.voice.VoicePluginInstall.state.value.phase)
        assertFalse(dev.chungjungsoo.gptmobile.data.voice.VoicePluginInstall.state.value.pending)
    }

    @Test fun firstVoiceLaunchInstallsAllThreeModelsAndRespectsSubsequentCancellationOrRemoval() = runTest {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val install = dev.chungjungsoo.gptmobile.data.voice.VoicePluginInstall
        val firstUse = context.getSharedPreferences(install.WORK, Context.MODE_PRIVATE)
        val scheduler = context.getSystemService(JobScheduler::class.java)
        if (runCatching { WorkManager.getInstance(context) }.isFailure) {
            WorkManager.initialize(context, androidx.work.Configuration.Builder().build())
        }
        install.cancel(context)
        firstUse.edit().clear().commit()
        try {
            val variant = KokoroModelVariant.ORIGINAL_FP32
            // A manual start/cancel can happen before the initial file checks finish.
            install.start(context, variant)
            install.cancel(context)
            install.onFirstVoiceLaunch(context, variant, installed = false)
            assertNull(scheduler.getPendingJob(install.JOB_ID))

            firstUse.edit().clear().commit()
            install.onFirstVoiceLaunch(context, variant, installed = false)
            val job = requireNotNull(scheduler.getPendingJob(install.JOB_ID))
            assertEquals(variant.name, job.extras.getString(install.NATIVE_VARIANT))
            assertEquals(LocalVoiceModelStore.TOTAL_BYTES + variant.downloadBytes + MediaPipeSpeechCatalog.model(MediaPipeSpeechCatalog.DEFAULT_ENGINE).downloadBytes, job.estimatedNetworkDownloadBytes)
            install.cancel(context)
            install.onFirstVoiceLaunch(context, variant, installed = false)
            assertNull(scheduler.getPendingJob(install.JOB_ID))

            firstUse.edit().clear().commit()
            install.onFirstVoiceLaunch(context, variant, installed = true)
            install.onFirstVoiceLaunch(context, variant, installed = false)
            assertNull(scheduler.getPendingJob(install.JOB_ID))
            install.start(context, variant)
            assertTrue(scheduler.getPendingJob(install.JOB_ID) != null)
        } finally {
            install.cancel(context)
            firstUse.edit().clear().commit()
        }
    }

    @Test fun missingQueuedJobIsReconciledWithoutAutomaticallySchedulingAnotherTransfer() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        if (runCatching { androidx.work.WorkManager.getInstance(context) }.isFailure) {
            androidx.work.WorkManager.initialize(context, androidx.work.Configuration.Builder().build())
        }
        val scheduler = context.getSystemService(JobScheduler::class.java)
        val install = dev.chungjungsoo.gptmobile.data.voice.VoicePluginInstall
        install.cancel(context)
        try {
            install.start(context)
            scheduler.cancel(install.JOB_ID)
            install.refresh(context)
            assertEquals("FAILED", install.state.value.phase)
            assertEquals("WORK_NOT_FOUND", install.state.value.failure)
            assertEquals("MISSING", install.state.value.pendingReason)
            assertTrue(scheduler.allPendingJobs.isEmpty())
        } finally {
            install.cancel(context)
        }
    }

    @Test fun retiredWorkerCallbacksCannotReplaceNewQueuedOrCompletedState() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        if (runCatching { androidx.work.WorkManager.getInstance(context) }.isFailure) {
            androidx.work.WorkManager.initialize(context, androidx.work.Configuration.Builder().build())
        }
        val scheduler = context.getSystemService(JobScheduler::class.java)
        val install = dev.chungjungsoo.gptmobile.data.voice.VoicePluginInstall
        install.cancel(context)
        try {
            install.start(context)
            val old = requireNotNull(requireNotNull(scheduler.getPendingJob(install.JOB_ID)).extras.getString(install.ATTEMPT))
            install.cancel(context)
            install.start(context)
            val current = requireNotNull(requireNotNull(scheduler.getPendingJob(install.JOB_ID)).extras.getString(install.ATTEMPT))
            install.observe("FAILED", "ASSET_FAILURE", owner = old)
            assertEquals("QUEUED", install.state.value.phase)
            install.observe("COMPLETED", owner = current)
            scheduler.cancel(install.JOB_ID)
            install.refresh(context)
            install.observe("WAITING_NETWORK", owner = old)
            assertEquals("COMPLETED", install.state.value.phase)
        } finally {
            install.cancel(context)
        }
    }

    @Test
    @Config(sdk = [33])
    fun retryWhileWorkManagerCancellationIsPendingCannotReadoptTheCancelledOwner() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val install = dev.chungjungsoo.gptmobile.data.voice.VoicePluginInstall
        val manager = mockk<WorkManager>()
        val enqueued = mockk<Operation>()
        val cancelling = mockk<Operation>()
        val cancelled = WorkFuture<Operation.State.SUCCESS>()
        val requests = mutableListOf<OneTimeWorkRequest>()
        var scheduled = emptyList<WorkInfo>()
        every { enqueued.result } returns WorkFuture<Operation.State.SUCCESS>().apply { complete(Operation.SUCCESS) }
        every { cancelling.result } returns cancelled
        every { manager.cancelUniqueWork(install.WORK) } returns enqueued
        every { manager.getWorkInfosForUniqueWork(install.WORK) } answers { WorkFuture<List<WorkInfo>>().apply { complete(scheduled) } }
        every { manager.enqueueUniqueWork(install.WORK, ExistingWorkPolicy.KEEP, any<OneTimeWorkRequest>()) } answers {
            val request = thirdArg<OneTimeWorkRequest>()
            requests += request
            val work = mockk<WorkInfo>()
            every { work.id } returns request.id
            every { work.tags } returns request.tags
            every { work.state } returns WorkInfo.State.RUNNING
            scheduled = listOf(work)
            enqueued
        }
        mockkObject(WorkManager.Companion)
        try {
            every { WorkManager.getInstance(context) } returns manager
            install.cancel(context)
            install.start(context)
            shadowOf(Looper.getMainLooper()).idle()
            val old = requireNotNull(requests.single().workSpec.input.getString(install.ATTEMPT))
            assertTrue(install.ownsAttempt(old))
            assertEquals("RUNNING", install.state.value.phase)

            // Android has accepted cancellation, but its database still reports
            // the old work as RUNNING when the user immediately retries.
            every { manager.cancelUniqueWork(install.WORK) } returns cancelling
            install.cancel(context)
            assertFalse(cancelled.isDone)
            install.start(context)
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(install.ownsAttempt(old))
            install.observe("RUNNING", owner = old)
            assertEquals("CANCELLED", install.state.value.phase)
            assertEquals(1, requests.size)

            scheduled = emptyList()
            cancelled.complete(Operation.SUCCESS)
            install.start(context)
            shadowOf(Looper.getMainLooper()).idle()
            val current = requireNotNull(requests.last().workSpec.input.getString(install.ATTEMPT))
            assertEquals(2, requests.size)
            assertFalse(current == old)
            assertTrue(install.ownsAttempt(current))
            install.observe("FAILED", "ASSET_FAILURE", owner = old)
            assertEquals("RUNNING", install.state.value.phase)
        } finally {
            install.cancel(context)
            unmockkObject(WorkManager.Companion)
        }
    }

    @Test fun schedulerReasonsAreClosedObservedValues() {
        val install = dev.chungjungsoo.gptmobile.data.voice.VoicePluginInstall
        assertEquals("CONNECTIVITY", install.pendingReason(JobScheduler.PENDING_JOB_REASON_CONSTRAINT_CONNECTIVITY))
        assertEquals("EXECUTING", install.pendingReason(JobScheduler.PENDING_JOB_REASON_EXECUTING))
        assertEquals("MISSING", install.pendingReason(JobScheduler.PENDING_JOB_REASON_INVALID_JOB_ID))
        assertNull(install.pendingReason(Int.MAX_VALUE))
    }

    @Test fun anOldNotificationCancelActionCannotCancelTheReplacementDownload() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        if (runCatching { androidx.work.WorkManager.getInstance(context) }.isFailure) {
            androidx.work.WorkManager.initialize(context, androidx.work.Configuration.Builder().build())
        }
        val scheduler = context.getSystemService(JobScheduler::class.java)
        val install = dev.chungjungsoo.gptmobile.data.voice.VoicePluginInstall
        val receiver = dev.chungjungsoo.gptmobile.data.voice.VoicePluginCancelReceiver()
        install.cancel(context)
        try {
            install.start(context)
            val old = requireNotNull(requireNotNull(scheduler.getPendingJob(install.JOB_ID)).extras.getString(install.ATTEMPT))
            val oldAction = install.notificationCancelAction(context, old)
            install.cancel(context)
            install.start(context)
            val current = requireNotNull(requireNotNull(scheduler.getPendingJob(install.JOB_ID)).extras.getString(install.ATTEMPT))
            val currentAction = install.notificationCancelAction(context, current)
            assertTrue(oldAction.isImmutable)
            assertTrue(currentAction.isImmutable)
            assertFalse(oldAction == currentAction)

            receiver.onReceive(context, install.notificationCancelRequest(context, old))
            assertEquals("QUEUED", install.state.value.phase)
            assertEquals(current, requireNotNull(scheduler.getPendingJob(install.JOB_ID)).extras.getString(install.ATTEMPT))

            val mismatchedIdentity = install.notificationCancelRequest(context, old).putExtra(install.ATTEMPT, current)
            receiver.onReceive(context, mismatchedIdentity)
            assertEquals("QUEUED", install.state.value.phase)

            receiver.onReceive(context, install.notificationCancelRequest(context, current))
            assertEquals("CANCELLED", install.state.value.phase)
            assertNull(scheduler.getPendingJob(install.JOB_ID))
        } finally {
            install.cancel(context)
        }
    }

    @Test fun savedStreamingVoiceReplacesTheOldNativeFallbackOnUpgrade() {
        val saved = mapOf("kokoro_voice" to "EMMA", "synthesis_language" to "en-GB", "synthesis_voices" to setOf("en-GB=bm_lewis", "ja=jm_kumo"))
        val restored = readVoicePreferences(saved)
        assertEquals(KokoroVoice.LEWIS, restored.kokoroVoice)
        assertEquals("bm_lewis", restored.synthesis.voiceId)
        assertEquals("jm_kumo", restored.synthesis.selectLanguage("ja").voiceId)
        val legacy = readVoicePreferences(mapOf("kokoro_voice" to "ADAM"))
        assertEquals(KokoroVoice.ADAM, legacy.kokoroVoice)
        assertEquals("am_adam", legacy.synthesis.voiceId)
    }

    @Test fun previewEngineReadsNormalSpeedAndKeepsAnExplicitRateWhenSwitchingPacks() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val models = mockk<LocalVoiceModelStore>(relaxed = true)
        val output = mockk<KokoroOutput>(relaxed = true)
        val supplied = io.mockk.slot<() -> Float>()
        val preview = VoiceSetupPreviewViewModel(context)
        val backend = VoiceBackendSettings(loaded = true)
        io.mockk.mockkStatic("dev.chungjungsoo.gptmobile.data.voice.KokoroVoiceOutputKt")
        try {
            every { createKokoroVoiceOutput(any(), any(), any(), capture(supplied), any()) } returns output
            val fresh = readVoicePreferences(emptyMap<String, Any>())
            preview.play(models, backend, fresh)
            assertEquals(1f, supplied.captured())
            preview.stop()
            val changed = VoiceSetupPreset.MULTILINGUAL.preferences(fresh.copy(rate = 1.2f), "switch")
            preview.play(models, backend, changed)
            assertEquals(1.2f, supplied.captured())
            preview.stop()
            preview.play(models, backend, changed.copy(rate = STANDARD_SPEECH_RATE))
            assertEquals(1f, supplied.captured())
        } finally {
            preview.stop()
            io.mockk.unmockkStatic("dev.chungjungsoo.gptmobile.data.voice.KokoroVoiceOutputKt")
        }
    }

    @Test fun speechRateStartsAtNormalSpeedAndKeepsExplicitChoicesAcrossUpgrades() {
        assertEquals(1f, STANDARD_SPEECH_RATE)
        assertEquals(1f, VoicePreferences().rate)
        assertEquals(1f, readVoicePreferences(emptyMap<String, Any>()).rate)
        for (saved in listOf(0.9f, 1.1f, 1.2f, 1.25f)) {
            assertEquals(saved, readVoicePreferences(mapOf("rate" to saved)).rate)
        }
        for (invalid in listOf(Float.NaN, Float.POSITIVE_INFINITY, "1.2")) {
            assertEquals(1f, readVoicePreferences(mapOf("rate" to invalid)).rate)
        }
    }

    @Test fun speechVolumeDefaultsToNeutralAndRecoversOnlyTheMalformedField() {
        assertEquals(1f, VoicePreferences().tuning.speechVolume)
        for (invalid in listOf(Float.NaN, Float.POSITIVE_INFINITY, "200%")) {
            val restored = readVoicePreferences(mapOf("speech_volume" to invalid, "rate" to 1.2f))
            assertEquals(1f, restored.tuning.speechVolume)
            assertEquals(1.2f, restored.rate)
        }
        assertEquals(0f, readVoicePreferences(mapOf("speech_volume" to -5f)).tuning.speechVolume)
        assertEquals(2f, readVoicePreferences(mapOf("speech_volume" to 8f)).tuning.speechVolume)
    }

    @Test fun speechVolumeAndExplicitRateSurviveSaveAndRestoreWithoutChangingDefaults() = runTest {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val preferences = context.getSharedPreferences("voice-volume-test", Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        val store = VoicePreferenceStore({ preferences }, backgroundScope)
        runCurrent()
        assertEquals(1f, requireNotNull(store.preferences.value).rate)
        assertEquals(1f, requireNotNull(store.preferences.value).tuning.speechVolume)
        store.save(requireNotNull(store.preferences.value).copy(rate = 1.2f, tuning = VoiceTuningPreferences(speechVolume = 1.6f)))
        runCurrent()
        val restored = VoicePreferenceStore({ preferences }, backgroundScope)
        runCurrent()
        assertEquals(1.2f, requireNotNull(restored.preferences.value).rate)
        assertEquals(1.6f, requireNotNull(restored.preferences.value).tuning.speechVolume)
        restored.save(requireNotNull(restored.preferences.value).copy(rate = Float.NaN, tuning = VoiceTuningPreferences(speechVolume = Float.NaN)))
        runCurrent()
        assertEquals(1f, preferences.getFloat("rate", -1f))
        assertEquals(1f, preferences.getFloat("speech_volume", -1f))
    }

    @Test fun singleThreadCalibrationChoiceSurvivesPreferenceRestore() {
        assertEquals(1, readVoicePreferences(mapOf("kokoro_threads" to 1)).kokoroThreads)
        assertEquals(1, readVoicePreferences(mapOf("kokoro_threads" to 0)).kokoroThreads)
        assertEquals(VoiceCpuSchedulingPolicy.deviceLimit(), readVoicePreferences(mapOf("kokoro_threads" to 99)).kokoroThreads)
    }

    @Test fun malformedFieldsDoNotDiscardValidChoicesOrGrantOnlineSpeech() {
        val value = readVoicePreferences(
            mapOf(
                "online" to "true", "captions" to false, "rate" to Float.NaN, "kokoro_threads" to "4",
                "language" to "en-CA", "review" to true, "voice" to 12, "automatic" to "false",
                "recognition_backend" to "UNKNOWN", "kokoro_voice" to "EMMA", "spoken_replies" to false,
                "litert_kokoro_bucket" to "UNSUPPORTED", "incremental_speech_input" to "false", "native_kokoro_model_variant" to "UNKNOWN"
            )
        )
        assertFalse(value.online)
        assertFalse(value.captions)
        assertFalse(value.spokenReplies)
        assertEquals(1f, value.rate)
        assertEquals(VoicePauseDuration.NATURAL, value.pause)
        assertEquals(VoicePerformanceMode.AUTO, value.performance)
        assertTrue(value.speakWhileGenerating)
        assertEquals(MediaPipeKokoroBucket.AUTO, value.kokoroBucket)
        assertTrue(value.incrementalSpeech)
        assertEquals(KokoroModelVariant.INT8, value.nativeModelVariant)
        assertEquals(VoiceCpuSchedulingPolicy.AUTO, value.kokoroThreads)
        assertEquals("en-CA", value.language)
        assertEquals("", value.voice)
        assertEquals(VoiceRecognitionBackend.LOCAL_MOONSHINE, value.recognitionBackend)
        assertEquals(KokoroVoice.EMMA, value.kokoroVoice)
        assertEquals(true, value.review)
    }

    @Test fun screenDisposalBeforeWriterRunsStillSavesLastSettings() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val views = ViewModelStore()
        try {
            val context = ApplicationProvider.getApplicationContext<Application>()
            val preferences = context.getSharedPreferences("voice-writer-test", Context.MODE_PRIVATE)
            preferences.edit().clear().commit()
            val store = VoicePreferenceStore({ preferences }, backgroundScope)
            val backend = VoiceBackendPreferenceStore({ context.getSharedPreferences("voice-writer-backend-test", Context.MODE_PRIVATE) }, backgroundScope)
            val model = VoicePreferencesViewModel(context, store, backend)
            views.put("voice", model)
            model.save(VoicePreferences(spokenReplies = true, kokoroThreads = 2))
            val requested = VoicePreferences(
                language = "fr-CA",
                recognitionBackend = VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE,
                synthesis = VoiceSynthesisPreferences("ja", mapOf("ja" to "jf_nezumi", "es" to "em_alex")),
                spokenReplies = false,
                online = false,
                kokoroVoice = KokoroVoice.HEART,
                kokoroThreads = VoiceCpuSchedulingPolicy.MAX_THREADS + 1,
                rate = 1f,
                pause = VoicePauseDuration.MINIMAL,
                performance = VoicePerformanceMode.FAST,
                speakWhileGenerating = false,
                kokoroBucket = MediaPipeKokoroBucket.TOKENS_128,
                incrementalSpeech = false,
                nativeModelVariant = KokoroModelVariant.ORIGINAL_FP32,
                tuning = VoiceTuningPreferences(
                    pronunciation = mapOf("CUDA" to "koo dah"),
                    localizedPronunciations = mapOf("pt" to mapOf("São" to "são"), "pt-PT-azores" to mapOf("Melo" to "mê lo")),
                    pronunciationLocales = mapOf("pt" to "pt-PT-azores")
                )
            )
            val expected = requested.copy(kokoroThreads = VoiceCpuSchedulingPolicy.deviceLimit(), tuning = requested.tuning.normalizedPronunciationLocales())
            model.save(requested)
            views.clear()
            runCurrent()
            assertEquals(expected, readVoicePreferences(preferences.all))
            assertEquals(expected, store.preferences.value)
            assertNull(store.saveError.value)
        } finally {
            views.clear()
            Dispatchers.resetMain()
        }
    }

    private class WorkFuture<T> : ListenableFuture<T> {
        private val future = CompletableFuture<T>()
        fun complete(value: T): Boolean = future.complete(value)
        override fun addListener(listener: Runnable, executor: Executor) {
            future.whenComplete { _, _ -> executor.execute(listener) }
        }
        override fun cancel(mayInterruptIfRunning: Boolean): Boolean = future.cancel(mayInterruptIfRunning)
        override fun isCancelled(): Boolean = future.isCancelled
        override fun isDone(): Boolean = future.isDone
        override fun get(): T = future.get()
        override fun get(timeout: Long, unit: TimeUnit): T = future.get(timeout, unit)
    }
}
