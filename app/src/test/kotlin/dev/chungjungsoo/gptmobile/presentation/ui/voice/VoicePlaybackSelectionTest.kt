package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.voice.KokoroVoice
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStatus
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeKokoroBucket
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechVoices
import dev.chungjungsoo.gptmobile.data.voice.PortugueseSpeechCatalog
import dev.chungjungsoo.gptmobile.data.voice.UnavailableVoicePhraseEngineFactory
import dev.chungjungsoo.gptmobile.data.voice.VoiceAzoresIsland
import dev.chungjungsoo.gptmobile.data.voice.VoiceLanguageOutput
import dev.chungjungsoo.gptmobile.data.voice.VoiceMessageIdentity
import dev.chungjungsoo.gptmobile.data.voice.VoiceMessagePlayback
import dev.chungjungsoo.gptmobile.data.voice.VoiceMessageReply
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoicePhraseEngine
import dev.chungjungsoo.gptmobile.data.voice.VoicePhraseEngineFactory
import dev.chungjungsoo.gptmobile.data.voice.VoicePortuguesePlayback
import dev.chungjungsoo.gptmobile.data.voice.VoicePortugueseProfile
import dev.chungjungsoo.gptmobile.data.voice.VoicePortugueseRegion
import dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechBackend
import dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationPair
import dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationTarget
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicePlaybackSelectionTest {
    @Test fun firstAutomaticTranslationWarmsItsSharedModelWithoutAcceptingADirection() {
        val pair = VoiceTranslationPair()
        val french = factory("multilingual-estelle")
        val cache = VoiceTranslationFactoryCache(factories = mapOf("fr-FR:estelle" to french))
        for (phase in listOf(VoicePhase.PAUSED, VoicePhase.STARTING, VoicePhase.LISTENING, VoicePhase.FINALIZING, VoicePhase.REVIEWING)) {
            assertSame(french, selectTranslationPreparationFactory(true, pair, cache, null, phase, false))
        }
        assertNull("Preparation must not resolve an unknown source", pair.resolve(null))
        val ordinary = factory("ordinary")
        val selected = selectVoicePlayback(ordinary, requireNotNull(MediaPipeSpeechVoices.forVoice("alba")), null)
        assertSame(ordinary, selected.factory)
        assertFalse("Preparation is not an accepted local reply", selected.requireLocalOutput)
    }

    @Test fun explicitFrenchSourcePreparesTheMatchingEnglishVoice() {
        val english = factory("multilingual-azelma")
        val cache = VoiceTranslationFactoryCache(factories = mapOf("en-US:azelma" to english, "fr-FR:estelle" to factory("french")))
        assertSame(english, selectTranslationPreparationFactory(true, VoiceTranslationPair(sourceLanguage = "fr-FR"), cache, null, VoicePhase.LISTENING, false))
    }

    @Test fun preparationNeverReplacesAnAcceptedOrActiveOutput() {
        val pair = VoiceTranslationPair()
        val cache = VoiceTranslationFactoryCache(factories = mapOf("fr-FR:estelle" to factory("prepared-french")))
        val accepted = VoiceTranslationPlayback(VoiceTranslationTarget("fr-FR", "en-US", "azelma"), factory("accepted-english"))
        for (phase in VoicePhase.entries) {
            assertNull(selectTranslationPreparationFactory(true, pair, cache, accepted, phase, false))
            assertNull(selectTranslationPreparationFactory(true, pair, cache, null, phase, true))
        }
        for (phase in listOf(VoicePhase.PREPARING, VoicePhase.SPEAKING, VoicePhase.THINKING, VoicePhase.ERROR, VoicePhase.CLOSED)) {
            assertNull(selectTranslationPreparationFactory(true, pair, cache, null, phase, false))
        }
    }

    @Test fun absentOrInvalidTranslationPreparationDoesNotSelectAnotherModel() {
        val pair = VoiceTranslationPair()
        val cache = VoiceTranslationFactoryCache(factories = mapOf("fr-FR:estelle" to factory("prepared-french")))
        assertNull(selectTranslationPreparationFactory(false, pair, cache, null, VoicePhase.LISTENING, false))
        assertNull(selectTranslationPreparationFactory(true, pair.copy(translationLanguage = "en-US"), cache, null, VoicePhase.LISTENING, false))
        assertNull(selectTranslationPreparationFactory(true, pair, cache.cleared(), null, VoicePhase.LISTENING, false))
        assertNull(selectTranslationPreparationFactory(true, pair.copy(sourceLanguage = "fr-FR"), cache, null, VoicePhase.LISTENING, false))
    }

    @Test fun retainedFrenchOutputSurvivesDefaultAndRestoredOrdinarySettingsTogether() {
        val translated = factory("multilingual-estelle")
        val retained = VoiceTranslationPlayback(VoiceTranslationTarget("en-US", "fr-FR", "estelle"), translated)
        val ordinaryStates = listOf(
            factory("initial-default-pocket") to requireNotNull(MediaPipeSpeechVoices.forVoice("alba")),
            factory("restored-pocket-marius") to requireNotNull(MediaPipeSpeechVoices.forVoice("marius")),
            factory("changed-ordinary-spanish") to requireNotNull(MediaPipeSpeechVoices.forVoice("lola"))
        )
        for ((ordinaryFactory, ordinaryProfile) in ordinaryStates) {
            val selected = selectVoicePlayback(ordinaryFactory, ordinaryProfile, retained)
            assertSame(translated, selected.factory)
            assertEquals("fr-FR", selected.profile.tag)
            assertTrue(selected.requireLocalOutput)
        }
    }

    @Test fun explicitOwnerClearingRestoresAllOrdinaryOutputSettings() {
        val ordinary = factory("ordinary-pocket")
        val profile = requireNotNull(MediaPipeSpeechVoices.forVoice("marius"))
        val accepted = VoiceTranslationPlayback(VoiceTranslationTarget("en-US", "fr-FR", "estelle"), factory("multilingual-estelle"))
        assertTrue(selectVoicePlayback(ordinary, profile, accepted).requireLocalOutput)
        val cleared = selectVoicePlayback(ordinary, profile, null)
        assertSame(ordinary, cleared.factory)
        assertSame(profile, cleared.profile)
        assertFalse(cleared.requireLocalOutput)
    }

    @Test fun retainedEnglishVoiceDoesNotFollowTheFutureOrdinaryFrenchSelection() {
        val acceptedFactory = factory("multilingual-eponine")
        val accepted = VoiceTranslationPlayback(VoiceTranslationTarget("fr-FR", "en-US", "eponine"), acceptedFactory)
        val selected = selectVoicePlayback(factory("ordinary-french"), requireNotNull(MediaPipeSpeechVoices.forVoice("estelle")), accepted)
        assertSame(acceptedFactory, selected.factory)
        assertEquals("eponine", accepted.target.voiceId)
        assertEquals("en-US", selected.profile.tag)
        assertTrue(selected.requireLocalOutput)
    }

    @Test fun explicitFactorySettingsChangesDoNotReplayThroughThePreviousFactory() {
        val ordinary = factory("ordinary-pocket")
        val profile = requireNotNull(MediaPipeSpeechVoices.forVoice("alba"))
        val accepted = VoiceTranslationPlayback(VoiceTranslationTarget("en-US", "fr-FR", "estelle"), factory("accepted-old-settings"))
        val previous = VoiceTranslationFactorySettings(1f, MediaPipeKokoroBucket.AUTO, true)
        for (next in listOf(previous.copy(rate = 1.25f), previous.copy(bucket = MediaPipeKokoroBucket.TOKENS_128), previous.copy(incrementalInput = false))) {
            val retained = translationPlaybackAfterSettingsChange(accepted, previous, next)
            val afterStop = selectVoicePlayback(ordinary, profile, retained)
            assertSame("The stopped reply must not keep its old factory for $next", ordinary, afterStop.factory)
            assertFalse(afterStop.requireLocalOutput)

            val replacement = factory("new-settings-$next")
            val replay = selectVoicePlayback(ordinary, profile, accepted.copy(factory = replacement))
            assertSame(replacement, replay.factory)
            assertEquals("fr-FR", replay.profile.tag)
            assertTrue(replay.requireLocalOutput)
        }
    }

    @Test fun unchangedExplicitSettingsKeepTheAcceptedFactoryAndLanguage() {
        val accepted = VoiceTranslationPlayback(VoiceTranslationTarget("en-US", "fr-FR", "estelle"), factory("accepted-current-settings"))
        val settings = VoiceTranslationFactorySettings(1.25f, MediaPipeKokoroBucket.TOKENS_128, false)
        val retained = translationPlaybackAfterSettingsChange(accepted, settings, settings.copy())
        assertSame(accepted, retained)
        val selected = selectVoicePlayback(factory("ordinary"), requireNotNull(MediaPipeSpeechVoices.forVoice("alba")), retained)
        assertSame(accepted.factory, selected.factory)
        assertEquals("fr-FR", selected.profile.tag)
        assertTrue(selected.requireLocalOutput)
        val warmCache = VoiceTranslationFactoryCache(factories = mapOf("fr-FR:estelle" to requireNotNull(accepted.factory)))
        assertSame(warmCache, warmCache.afterSettingsChange(settings, settings.copy()))
        assertSame(accepted.factory, warmCache["fr-FR:estelle"])
    }

    @Test fun changedFactorySettingsImmediatelyInvalidateEveryWarmFactory() {
        val settings = VoiceTranslationFactorySettings(1f, MediaPipeKokoroBucket.AUTO, true)
        val warmCache = VoiceTranslationFactoryCache(factories = mapOf("fr-FR:estelle" to factory("old-french"), "en-US:azelma" to factory("old-english")))
        val pair = VoiceTranslationPair()
        for (next in listOf(settings.copy(rate = 1.25f), settings.copy(bucket = MediaPipeKokoroBucket.TOKENS_128), settings.copy(incrementalInput = false))) {
            val invalidated = warmCache.afterSettingsChange(settings, next)
            assertNull("A replay or draft must not find a warm French factory for $next", invalidated["fr-FR:estelle"])
            assertNull(invalidated["en-US:azelma"])
            assertEquals(warmCache.generation + 1, invalidated.generation)

            val replacement = factory("new-french-$next")
            val ready = invalidated.publish(invalidated.preparation(next, pair), next, pair, mapOf("fr-FR:estelle" to replacement))
            assertSame(replacement, ready["fr-FR:estelle"])
        }
    }

    @Test fun latePreparationCannotRestoreTheCacheAfterSettingsChanged() {
        val settings = VoiceTranslationFactorySettings(1f, MediaPipeKokoroBucket.AUTO, true)
        val next = settings.copy(rate = 1.25f)
        val pair = VoiceTranslationPair()
        val cache = VoiceTranslationFactoryCache()
        val oldPreparation = cache.preparation(settings, pair)
        val invalidated = cache.afterSettingsChange(settings, next)
        val stale = invalidated.publish(oldPreparation, next, pair, mapOf("fr-FR:estelle" to factory("old-french")))
        assertSame(invalidated, stale)
        assertNull(stale["fr-FR:estelle"])
    }

    @Test fun latePreparationCannotRestoreTheCacheAfterSettingsChangeBack() {
        val settings = VoiceTranslationFactorySettings(1f, MediaPipeKokoroBucket.AUTO, true)
        val changed = settings.copy(incrementalInput = false)
        val pair = VoiceTranslationPair()
        val cache = VoiceTranslationFactoryCache()
        val oldPreparation = cache.preparation(settings, pair)
        val restored = cache.afterSettingsChange(settings, changed).afterSettingsChange(changed, settings)
        val stale = restored.publish(oldPreparation, settings, pair, mapOf("fr-FR:estelle" to factory("old-french")))
        assertSame(restored, stale)
        assertNull(stale["fr-FR:estelle"])
        val replacement = factory("fresh-french")
        val ready = restored.publish(restored.preparation(settings, pair), settings, pair, mapOf("fr-FR:estelle" to replacement))
        assertSame(replacement, ready["fr-FR:estelle"])
    }

    @Test fun preparationMustMatchTheCurrentFactoryConfigurationAndLanguagePair() {
        val settings = VoiceTranslationFactorySettings(1f, MediaPipeKokoroBucket.AUTO, true)
        val pair = VoiceTranslationPair()
        val cache = VoiceTranslationFactoryCache()
        val request = cache.preparation(settings, pair)
        val prepared = mapOf("fr-FR:estelle" to factory("prepared-french"))
        assertSame(cache, cache.publish(request, settings.copy(bucket = MediaPipeKokoroBucket.TOKENS_128), pair, prepared))
        assertSame(cache, cache.publish(request, settings, pair.copy(sourceLanguage = "en-US"), prepared))
        assertSame(cache, cache.publish(request, settings, null, prepared))
    }

    @Test fun textOnlyTranslationRetainsPortugalAndCannotReuseAnOrdinaryBrazilianFactory() {
        val ordinary = factory("ordinary-rafael")
        val brazil = requireNotNull(MediaPipeSpeechVoices.forVoice("rafael"))
        val target = requireNotNull(VoiceTranslationPair(translationLanguage = "pt-PT", translationOutput = VoiceLanguageOutput.TEXT_ONLY).normalized().resolve("en-US"))
        val selected = selectVoicePlayback(ordinary, brazil, VoiceTranslationPlayback(target, null))
        assertEquals("pt-PT", selected.profile.tag)
        assertEquals(listOf("tugao") + PortugueseSpeechCatalog.VOICES, selected.profile.voices)
        assertFalse(selected.canSpeak)
        assertTrue(selected.requireLocalOutput)
        assertTrue(selected.factory is UnavailableVoicePhraseEngineFactory)
    }

    @Test fun ordinaryPortugalSelectionCannotReuseAnyInstalledBrazilianVoiceOrSystemFallback() {
        val selected = selectVoicePlayback(
            factory("ordinary-rafael"),
            requireNotNull(MediaPipeSpeechVoices.forVoice("rafael")),
            null,
            requestedLanguage = "pt-PT",
            requestedOutput = VoiceLanguageOutput.SPOKEN
        )
        assertFalse(selected.canSpeak)
        assertTrue(selected.requireLocalOutput)
        assertEquals("pt-PT", selected.profile.tag)
        assertTrue(selected.factory is UnavailableVoicePhraseEngineFactory)
    }

    @Test fun textOnlyDestinationDoesNotPrewarmEvenIfACacheContainsAnOldVoice() {
        val pair = VoiceTranslationPair(translationLanguage = "pt-PT", sourceLanguage = "en-US", translationOutput = VoiceLanguageOutput.TEXT_ONLY).normalized()
        val cache = VoiceTranslationFactoryCache(factories = mapOf("pt-PT:" to factory("unexpected-portugal"), "pt-BR:rafael" to factory("brazil")))
        for (phase in listOf(VoicePhase.PAUSED, VoicePhase.STARTING, VoicePhase.LISTENING, VoicePhase.FINALIZING, VoicePhase.REVIEWING)) {
            assertNull(selectTranslationPreparationFactory(true, pair, cache, null, phase, false))
        }
        val english = factory("english")
        val englishCache = VoiceTranslationFactoryCache(factories = mapOf("en-US:azelma" to english))
        assertSame(english, selectTranslationPreparationFactory(true, pair.copy(sourceLanguage = "pt-PT"), englishCache, null, VoicePhase.LISTENING, false))
    }

    @Test fun malformedPortugalTargetCannotBorrowBrazilianAudioEvenWithAFactory() {
        val invalid = VoiceTranslationPlayback(VoiceTranslationTarget("en-US", "pt-PT", "rafael", VoiceLanguageOutput.SPOKEN), factory("wrong-brazil"))
        val selected = selectVoicePlayback(factory("ordinary"), requireNotNull(MediaPipeSpeechVoices.forVoice("alba")), invalid)
        assertFalse(selected.canSpeak)
        assertTrue(selected.requireLocalOutput)
        assertTrue(selected.factory is UnavailableVoicePhraseEngineFactory)
    }

    @Test fun textOnlyFactoryIsStableAcrossPresentationUpdatesAndVoiceChanges() {
        val brazil = requireNotNull(MediaPipeSpeechVoices.forVoice("rafael"))
        val english = requireNotNull(MediaPipeSpeechVoices.forVoice("alba"))
        val before = selectVoicePlayback(factory("before"), brazil, null, "pt-PT")
        val after = selectVoicePlayback(factory("after"), english, null, "pt-PT")
        val target = requireNotNull(VoiceTranslationPair(translationLanguage = "pt-PT", translationOutput = VoiceLanguageOutput.TEXT_ONLY).normalized().resolve("en-US"))
        val translated = selectVoicePlayback(factory("translation"), brazil, VoiceTranslationPlayback(target, null))
        assertSame(before.factory, after.factory)
        assertSame(before.factory, translated.factory)
        assertFalse(before.factory.isReady())
    }

    @Test fun ordinaryPortugueseNeverUsesSystemFallbackAndMissingPackBecomesReadableText() {
        var ready = false
        val portuguese = object : VoicePhraseEngineFactory {
            override val identity = "portuguese-pack"
            override val selectedBackend = VoiceSpeechBackend.PORTUGUESE_CPU
            override fun isReady() = ready
            override fun create(directory: File, lexicon: String, threads: Int): VoicePhraseEngine = error("Selection cannot open an engine")
        }
        val absent = selectVoicePlayback(portuguese, PortugueseSpeechCatalog.profile, null)
        assertFalse(absent.canSpeak)
        assertTrue(absent.requireLocalOutput)
        ready = true
        val installed = selectVoicePlayback(portuguese, PortugueseSpeechCatalog.profile, null)
        assertTrue(installed.canSpeak)
        assertTrue(installed.requireLocalOutput)
        assertSame(portuguese, installed.factory)
        assertFalse(selectVoicePlayback(factory("previous-english-engine"), PortugueseSpeechCatalog.profile, null).canSpeak)
    }

    @Test fun acceptedOrdinaryPortugueseOutputOwnsItsFactoryAcrossGlobalLanguageChanges() {
        val profile = VoicePortugueseProfile(VoicePortugueseRegion.AZORES, VoiceAzoresIsland.SAO_MIGUEL, .5f)
        val accepted = requireNotNull(VoicePortuguesePlayback.capture(VoiceResponsePolicy.REPLY_AZOREAN_PORTUGUESE, "portuguese-f3", VoiceLanguageOutput.SPOKEN, profile))
        val portuguese = factory("original-female-light-sao-miguel")
        val current = factory("new-brazilian-selection")
        val brazil = requireNotNull(MediaPipeSpeechVoices.forVoice("rafael"))
        val output = selectVoicePlayback(current, brazil, null, "pt-BR", retainedPortuguese = VoicePortuguesePlaybackOutput(accepted, portuguese))
        assertSame(portuguese, output.factory)
        assertEquals("pt-PT", output.profile.tag)
        assertTrue(output.canSpeak)
        assertTrue(output.requireLocalOutput)
        assertFalse(selectVoicePlayback(current, brazil, null, "pt-BR", retainedPortuguese = VoicePortuguesePlaybackOutput(accepted, null)).canSpeak)
        val unknown = selectVoicePlayback(current, brazil, null, "pt-BR", retainedPortuguese = VoicePortuguesePlaybackOutput(null, null))
        assertFalse(unknown.canSpeak)
        assertTrue(unknown.requireLocalOutput)
        assertEquals("pt-PT", unknown.profile.tag)
        val textOnly = accepted.copy(output = "TEXT_ONLY", voiceId = "")
        assertFalse(selectVoicePlayback(current, brazil, null, "pt-BR", retainedPortuguese = VoicePortuguesePlaybackOutput(textOnly, portuguese)).canSpeak)
    }

    @Test fun translationPreparationSeparatesPortugueseIslandCoverageAndVoiceIdentity() {
        val target = requireNotNull(VoiceTranslationPair(translationLanguage = "pt-PT", sourceLanguage = "en-US").normalized().resolve(null))
        val regional = target.copy(portugueseProfile = VoicePortugueseProfile(VoicePortugueseRegion.AZORES, VoiceAzoresIsland.SAO_MIGUEL, .5f))
        val keys = listOf(target, regional, regional.copy(voiceId = PortugueseSpeechCatalog.DEFAULT_VOICE), regional.copy(portugueseProfile = regional.portugueseProfile.copy(accentStrength = 1f))).map(::voiceTranslationFactoryKey)
        assertEquals(4, keys.distinct().size)
        val portuguese = factory("portuguese-female-mainland")
        val pair = VoiceTranslationPair(translationLanguage = "pt-PT", sourceLanguage = "en-US").normalized()
        val cache = VoiceTranslationFactoryCache(factories = mapOf(voiceTranslationFactoryKey(target) to portuguese))
        assertSame(portuguese, selectTranslationPreparationFactory(true, pair, cache, null, VoicePhase.LISTENING, false))
        assertNull(selectTranslationPreparationFactory(true, pair.copy(portugueseProfile = regional.portugueseProfile), cache, null, VoicePhase.LISTENING, false))
    }

    @Test fun spokenAzoreanTranslationChecksStoreDespiteStaleReadiness() {
        val profile = VoicePortugueseProfile(VoicePortugueseRegion.AZORES, VoiceAzoresIsland.SAO_MIGUEL, .5f)
        val target = VoiceTranslationTarget("en-US", "pt-PT", PortugueseSpeechCatalog.DEFAULT_VOICE, VoiceLanguageOutput.SPOKEN, profile)
        assertTrue(shouldPrepareSpokenTranslation(target, cachedModelReady = false))
        assertTrue(shouldPrepareSpokenTranslation(target, cachedModelReady = true))
        assertFalse(shouldPrepareSpokenTranslation(target.copy(output = VoiceLanguageOutput.TEXT_ONLY, voiceId = ""), cachedModelReady = true))
        val french = VoiceTranslationTarget("en-US", "fr-FR", "estelle")
        assertFalse(shouldPrepareSpokenTranslation(french, cachedModelReady = false))
        assertTrue(shouldPrepareSpokenTranslation(french, cachedModelReady = true))
    }

    @Test fun missingPortuguesePackShowsActionableRecoveryWithoutOverridingTextOnly() {
        for (language in listOf("pt-PT", "pt-PT-azores")) {
            for (status in listOf(null, LocalVoiceModelStatus.NOT_INSTALLED, LocalVoiceModelStatus.FAILED, LocalVoiceModelStatus.CHECKING, LocalVoiceModelStatus.DOWNLOADING)) {
                assertTrue(portuguesePackNotice(language, VoiceLanguageOutput.SPOKEN, status).orEmpty().isNotBlank())
                assertNull(portuguesePackNotice(language, VoiceLanguageOutput.TEXT_ONLY, status))
            }
            assertNull(portuguesePackNotice(language, VoiceLanguageOutput.SPOKEN, LocalVoiceModelStatus.READY))
        }
        assertNull(portuguesePackNotice("pt-BR", VoiceLanguageOutput.SPOKEN, LocalVoiceModelStatus.NOT_INSTALLED))
    }

    @Test fun enginePreparationDoesNotPermanentlyMuteFreshReplies() {
        val playback = VoiceMessagePlayback()
        playback.observe(emptyList(), true)
        val reply = VoiceMessageReply(VoiceMessageIdentity(1, "azores"), "Olá, tudo bem?", complete = true)
        val preparing = VoicePlaybackAdmission(foreground = true, backendLoaded = false, autoplayAllowed = true)
        assertTrue(preparing.observeAutoplay)
        assertFalse(preparing.canDeliver)
        playback.observe(listOf(reply), preparing.observeAutoplay)
        assertTrue(requireNotNull(playback.peek()).readAloud)
        val ready = preparing.copy(backendLoaded = true)
        assertTrue(ready.canDeliver)
        playback.observe(listOf(reply), ready.observeAutoplay)
        assertEquals(reply, playback.next())
    }

    @Test fun preparationNeverReenablesExplicitlyMutedOrBackgroundReplies() {
        for (admission in listOf(
            VoicePlaybackAdmission(foreground = false, backendLoaded = false, autoplayAllowed = true),
            VoicePlaybackAdmission(foreground = true, backendLoaded = false, autoplayAllowed = false)
        )) {
            val playback = VoiceMessagePlayback()
            playback.observe(emptyList(), true)
            val reply = VoiceMessageReply(VoiceMessageIdentity(1, "azores"), "Olá", complete = true)
            playback.observe(listOf(reply), admission.observeAutoplay)
            playback.observe(listOf(reply), true)
            assertFalse(requireNotNull(playback.next()).readAloud)
        }
    }

    @Test fun acceptedPortugueseReplyCanBeReplayedAfterInstallingThePack() {
        val profile = VoicePortugueseProfile(VoicePortugueseRegion.AZORES, VoiceAzoresIsland.SAO_MIGUEL, .5f)
        val accepted = requireNotNull(VoicePortuguesePlayback.capture(VoiceResponsePolicy.REPLY_AZOREAN_PORTUGUESE, PortugueseSpeechCatalog.DEFAULT_VOICE, VoiceLanguageOutput.SPOKEN, profile))
        assertFalse(portugueseReplayAvailable(accepted, LocalVoiceModelStatus.NOT_INSTALLED))
        assertFalse(portugueseReplayAvailable(accepted, LocalVoiceModelStatus.CHECKING))
        assertTrue(portugueseReplayAvailable(accepted, LocalVoiceModelStatus.READY))
        assertFalse(portugueseReplayAvailable(null, LocalVoiceModelStatus.READY))
        assertFalse(portugueseReplayAvailable(accepted.copy(output = "TEXT_ONLY", voiceId = ""), LocalVoiceModelStatus.READY))
    }

    @Test fun portuguesePlaybackDoesNotRequireSavedKokoroVoice() {
        val portuguese = object : VoicePhraseEngineFactory {
            override val identity = "portuguese-voice"
            override val selectedBackend = VoiceSpeechBackend.PORTUGUESE_CPU
            override fun create(directory: File, lexicon: String, threads: Int): VoicePhraseEngine = error("Selection must not open a speech engine")
        }
        assertSame(KokoroVoice.HEART, portuguesePlaybackToken(null, portuguese))
        assertSame(KokoroVoice.HEART, portuguesePlaybackToken(KokoroVoice.HEART, portuguese))
        assertNull(portuguesePlaybackToken(null, factory("other")))
    }

    @Test fun failedSpeechPreparationPreservesTranslationAndAllowsLaterRecovery() = runTest {
        for (target in listOf(
            VoiceTranslationTarget("en-US", "fr-FR", "estelle"),
            VoiceTranslationTarget("en-US", "pt-PT", PortugueseSpeechCatalog.DEFAULT_VOICE)
        )) {
            val failed = prepareTranslationVoiceOrText(target, true, null) { error("Unavailable model") }
            assertNull(failed)
            assertTrue(requireNotNull(translationVoiceRecoveryNotice(target, true, failed)).contains("Translation is available as text"))
            val selection = selectVoicePlayback(factory("ordinary"), requireNotNull(MediaPipeSpeechVoices.forVoice("alba")), VoiceTranslationPlayback(target, failed))
            assertFalse(selection.canSpeak)
            assertTrue(selection.requireLocalOutput)
            assertEquals(target.targetLanguage, selection.profile.tag)
            assertEquals(target.targetLanguage, target.responsePolicy.targetLanguageTag)
            val available = factory("repaired")
            assertSame(available, prepareTranslationVoiceOrText(target, true, available) { error("Ready cache must be reused") })
            assertNull(translationVoiceRecoveryNotice(target, true, available))
        }
    }

    @Test fun explicitMuteAndTextOnlyTranslationNeverPrepareAnAudioEngine() = runTest {
        val target = VoiceTranslationTarget("en-US", "fr-FR", "estelle")
        val text = target.copy(voiceId = "", output = VoiceLanguageOutput.TEXT_ONLY)
        for ((requested, spoken) in listOf(target to false, text to true)) {
            assertNull(prepareTranslationVoiceOrText(requested, spoken, null) { error("Audio preparation forbidden") })
            assertNull(translationVoiceRecoveryNotice(requested, spoken, null))
        }
        val failure = runCatching {
            prepareTranslationVoiceOrText(target, true, null) { throw CancellationException("Obsolete owner") }
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
    }

    private fun factory(name: String) = object : VoicePhraseEngineFactory {
        override val identity = name
        override fun create(directory: File, lexicon: String, threads: Int): VoicePhraseEngine = error("Selection must not open a speech engine")
    }
}
