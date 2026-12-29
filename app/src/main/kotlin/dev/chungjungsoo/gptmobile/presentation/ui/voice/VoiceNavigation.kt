package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import dev.chungjungsoo.gptmobile.RuntimePlugin
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelState
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStatus
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechCatalog
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechEngine
import dev.chungjungsoo.gptmobile.data.voice.VoiceInstallState
import dev.chungjungsoo.gptmobile.data.voice.VoicePluginInstall
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionBackend
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionConfiguration
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionModel
import dev.chungjungsoo.gptmobile.data.voice.VoiceReplyLanguages
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechBackend
import dev.chungjungsoo.gptmobile.presentation.common.Route
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

internal fun NavGraphBuilder.voiceNavigation(navController: NavHostController, onReportDownload: () -> Unit = {}, disableVoice: () -> Unit = {}, origin: () -> Offset) {
    composable(Route.VOICE_ENTRY, enterTransition = { fadeIn(tween(150)) }, exitTransition = { fadeOut(tween(150)) }) {
        val model: VoiceEntryViewModel = hiltViewModel()
        val state by model.state.collectAsStateWithLifecycle()
        val modelPreparation by model.gatewayModelPreparation.collectAsStateWithLifecycle()
        LaunchedEffect(state.route) {
            state.route?.let { route -> navController.navigate(route) { popUpTo(Route.VOICE_ENTRY) { inclusive = true } } }
        }
        val voiceSettings: VoicePreferencesViewModel = hiltViewModel()
        val backendOwner: VoiceBackendViewModel = hiltViewModel()
        val previewOwner: VoiceSetupPreviewViewModel = hiltViewModel()
        val preview by previewOwner.state.collectAsStateWithLifecycle()
        val backend by backendOwner.state.collectAsStateWithLifecycle()
        val preferences by voiceSettings.preferences.collectAsStateWithLifecycle()
        val saveError by voiceSettings.saveError.collectAsStateWithLifecycle()
        val setupApplying by voiceSettings.setupApplying.collectAsStateWithLifecycle()
        val setupError by voiceSettings.setupError.collectAsStateWithLifecycle()
        val setupPlans by voiceSettings.setupPlans.collectAsStateWithLifecycle()
        val setupTargetPlan by voiceSettings.setupTargetPlan.collectAsStateWithLifecycle()
        val bundledVoice = RuntimePlugin.VOICE.bundled
        val acceptedSetupPlan = if (bundledVoice) setupTargetPlan ?: preferences?.let(VoiceSetupPlan::restore) else null
        var advancedSetup by rememberSaveable { mutableStateOf(false) }
        var choosePreset by rememberSaveable { mutableStateOf(false) }
        LaunchedEffect(backendOwner, preferences) {
            preferences?.let {
                backendOwner.configurePortuguese(it.portugueseProfile)
                backendOwner.configureSpeech(it.synthesis.nativeVoice(it.kokoroVoice), it.rate, it.kokoroBucket, it.incrementalSpeech, it.nativeModelVariant, it.synthesis)
            }
        }
        val stores by voiceSettings.modelStores.collectAsStateWithLifecycle()
        val moonshine = stores?.moonshine?.state?.collectAsStateWithLifecycle()?.value
        val recognitionConfiguration = preferences?.recognitionConfiguration ?: VoiceRecognitionConfiguration()
        val recognitionStore = stores?.recognition?.store(recognitionConfiguration)
        val recognition = recognitionStore?.state?.collectAsStateWithLifecycle()?.value
        LaunchedEffect(recognitionStore) { recognitionStore?.refresh(forceVerification = false) }
        val setupRecognitionStore = acceptedSetupPlan?.recognition?.let { stores?.recognition?.store(it) }
        val setupRecognition = if (acceptedSetupPlan == null) recognition else setupRecognitionStore?.state?.collectAsStateWithLifecycle()?.value
        LaunchedEffect(setupRecognitionStore) { setupRecognitionStore?.refresh(forceVerification = false) }
        val kokoro = stores?.kokoro?.state?.collectAsStateWithLifecycle()?.value
        val defaultStreaming = stores?.defaultStreaming?.state?.collectAsStateWithLifecycle()?.value
        val context = LocalContext.current
        val androidRecognition = preferences?.recognitionBackend == VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        DisposableEffect(lifecycle, previewOwner) {
            val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) previewOwner.stop() }
            lifecycle.addObserver(observer)
            onDispose {
                lifecycle.removeObserver(observer)
                previewOwner.stop()
            }
        }
        val lifecycleState by lifecycle.currentStateFlow.collectAsStateWithLifecycle()
        val voiceInstalled = androidx.compose.runtime.remember(context, lifecycleState) { RuntimePlugin.VOICE.available }
        LaunchedEffect(voiceInstalled) { if (!bundledVoice) backendOwner.refreshRuntime() }
        val offlineService = androidRecognition &&
            androidx.compose.runtime.remember(context, lifecycleState) {
                android.speech.SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
            }
        val modelsReady = preferences != null &&
            (androidRecognition || voiceInstalled && recognitionConfiguration.model in VoiceRuntimeChoices.recognition(bundledVoice)) &&
            (preferences?.spokenReplies != true || voiceInstalled) &&
            preferences?.setupSelection != VoiceSetupSelection.REQUIRED &&
            preferences?.setupOperationId == null &&
            !setupApplying &&
            setupError == null &&
            backend.loaded &&
            (acceptedSetupPlan?.progress(setupRecognition, backend.streamingModels[acceptedSetupPlan.preset.engine], backend.pocketForcedAlignmentModel, backend.pocketPortugalModel)?.ready != false) &&
            (setupTargetPlan == null || (preferences?.setupSelection == setupTargetPlan?.preset?.selection && setupTargetPlan?.matchesRecognition(recognitionConfiguration) == true && backend.backend == setupTargetPlan?.preset?.speechBackend)) &&
            (androidRecognition || recognitionConfiguration.model.supportsLanguage(preferences?.language.orEmpty())) &&
            voiceEntryModelsReady(recognition, kokoro, backend, preferences?.spokenReplies != false, if (androidRecognition) offlineService else null)
        val currentModelsReady by rememberUpdatedState(modelsReady)
        val installation by VoicePluginInstall.state.collectAsStateWithLifecycle()
        LaunchedEffect(voiceSettings, lifecycle, state.loaded, state.route) {
            if (state.loaded && state.route == null) {
                lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    model.refreshProfiles()
                    voiceSettings.onVoiceLaunch()
                }
            }
        }
        LaunchedEffect(context, lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    VoicePluginInstall.refresh(context)
                    delay(5_000)
                }
            }
        }
        fun openAdvanced() {
            previewOwner.stop()
            VoicePluginInstall.cancel(context)
            voiceSettings.abandonSetup { saved ->
                if (saved) {
                    advancedSetup = true
                    choosePreset = false
                    voiceSettings.showIntroductionPage(VoiceIntroductionPage.SETUP)
                }
            }
        }

        val selectedPlan = acceptedSetupPlan
        val preset = selectedPlan?.preset
        val presetMatches = selectedPlan != null && preferences?.recognitionConfiguration?.let(selectedPlan::matchesRecognition) == true && backend.backend == preset?.speechBackend
        val showPresets = setupApplying || setupError != null || !advancedSetup && (choosePreset || preferences?.setupSelection == VoiceSetupSelection.REQUIRED || setupTargetPlan != null || preferences?.setupOperationId != null || presetMatches)
        val selectedInstall = selectedPlan?.let { selected ->
            installation.takeIf { it.planId == selected.install.identity }
        } ?: VoiceInstallState()
        val recommended = if (java.util.Locale.forLanguageTag(preferences?.language.orEmpty()).language == "en") VoiceSetupPreset.ENGLISH else VoiceSetupPreset.MULTILINGUAL
        val candidateStore = if (bundledVoice && showPresets) setupPlans?.values?.firstOrNull()?.recognition?.let { stores?.recognition?.store(it) } else null
        val candidateRecognition = candidateStore?.state?.collectAsStateWithLifecycle()?.value
        LaunchedEffect(candidateStore) { candidateStore?.refresh(forceVerification = false) }
        val remaining = setupPlans.orEmpty().mapValues { (_, plan) ->
            plan.progress(candidateRecognition, backend.streamingModels[plan.preset.engine], backend.pocketForcedAlignmentModel, backend.pocketPortugalModel).remainingBytes
        }
        fun acceptPlan(selected: VoiceSetupPlan) {
            previewOwner.stop()
            choosePreset = false
            voiceSettings.selectSetupPlan(selected)
        }
        fun retryPlan() {
            selectedPlan?.let { selected ->
                if (setupError != null || preferences?.setupOperationId != null) {
                    acceptPlan(selected)
                } else {
                    backendOwner.selectBackend(selected.preset.speechBackend)
                    VoicePluginInstall.startPlan(context, selected.install)
                }
            }
        }
        val firstUse = preferences?.takeIf { !it.introduction.completed && !advancedSetup }?.let { saved ->
            val usePacks = bundledVoice && showPresets
            val active = selectedPlan?.takeIf { usePacks && !choosePreset }
            val candidate = if (usePacks && active == null) setupPlans?.get(recommended) else null
            val profile = if (modelsReady) backend.synthesisProfile(saved.synthesis) else null
            val currentVoice = if (backend.backend.usesKokoroVoices) saved.synthesis.voiceId else backend.streamingVoiceId
            val ready = modelsReady && !choosePreset
            val request = rememberVoiceSetupDownload(
                setupPlans,
                setupApplying,
                setupError,
                active,
                choosePreset,
                remaining,
                { context.noBackupFilesDir.usableSpace },
                ::acceptPlan
            )
            VoiceFirstUse(
                name = when {
                    ready && !saved.spokenReplies -> "Text replies"
                    ready -> currentVoice?.let { if (backend.backend.usesKokoroVoices) it.substringAfter('_').replaceFirstChar(Char::uppercaseChar) else VoiceReplyLanguages.voiceLabel(it) } ?: "Voice"
                    usePacks -> {
                        val choice = active?.preset ?: recommended
                        VoiceReplyLanguages.voiceLabel(choice.outputVoiceId(saved.language))
                    }
                    !voiceInstalled -> "Android speech"
                    else -> "Choose a voice"
                },
                language = when {
                    ready -> if (saved.spokenReplies) profile?.tag ?: saved.language else saved.language
                    usePacks -> (active?.preset ?: recommended).outputLanguageTag(saved.language)
                    else -> saved.language
                },
                ready = ready,
                applying = setupApplying || request.pending != null,
                setupError = setupError ?: request.error,
                installation = selectedInstall,
                progress = active?.progress(setupRecognition, backend.streamingModels[active.preset.engine], backend.pocketForcedAlignmentModel, backend.pocketPortugalModel),
                downloadBytes = candidate?.let { remaining[it.preset] ?: it.downloadBytes },
                offerPacks = usePacks,
                previewState = preview,
                play = if (ready && saved.spokenReplies && stores != null) {
                    { stores?.kokoro?.let { previewOwner.play(it, backend, saved) } }
                } else {
                    null
                },
                stop = previewOwner::stop,
                download = { candidate?.let(request.accept) },
                retry = ::retryPlan,
                pause = { VoicePluginInstall.cancel(context) },
                type = {
                    previewOwner.stop()
                    // Typing never declares unfinished voice packs ready. Re-entry can resume setup.
                    model.start(enable = true, textFirst = true)
                }
            )
        }
        VoiceEntryScreen(
            state.copy(loaded = state.loaded && preferences != null, error = state.error ?: saveError),
            origin(),
            model::select,
            {
                if (modelsReady) {
                    previewOwner.stop()
                    voiceSettings.finishIntroduction { saved -> if (saved && currentModelsReady) model.start(enable = true) }
                }
            },
            { navController.navigateUp() },
            { navController.navigate(Route.AI_PLATFORMS) },
            firstUse = firstUse,
            modelPreparation = modelPreparation[state.selected],
            recheckModel = { model.recheckGatewayModel(state.selected) },
            modelsReady = modelsReady,
            showInstallation = setupTargetPlan != null || preferences?.setupSelection?.preset != null || choosePreset || installation.pending || installation.phase in setOf("FAILED", "CANCELLED"),
            introduction = preferences?.introduction,
            changePage = {
                previewOwner.stop()
                voiceSettings.showIntroductionPage(it)
            },
            skip = {
                previewOwner.stop()
                voiceSettings.finishIntroduction { saved -> if (saved) navController.navigateUp() }
            },
            advanced = ::openAdvanced,
            gatewaySpeech = backend.backend == VoiceSpeechBackend.GATEWAY_CUDA,
            personalize = {
                preferences?.let { saved ->
                    VoiceIntroductionPersonalization(
                        preferences = saved,
                        backend = backend,
                        speechReady = backend.speechModelReady(kokoro),
                        previewState = preview,
                        save = voiceSettings::save,
                        selectStreamingVoice = backendOwner::selectStreamingVoice,
                        preview = { voiceId, samplePreferences ->
                            stores?.kokoro?.let { models ->
                                previewOwner.audition(models, samplePreferences) { backendOwner.previewSettings(voiceId, samplePreferences) }
                            }
                        },
                        stopPreview = previewOwner::stop,
                        setup = {
                            choosePreset = true
                            advancedSetup = false
                            voiceSettings.showIntroductionPage(VoiceIntroductionPage.SETUP)
                        },
                        next = { voiceSettings.showIntroductionPage(VoiceIntroductionPage.READY) }
                    )
                }
            },
            setup = {
                val savedSetup = preferences
                if (savedSetup == null) {
                    androidx.compose.material3.LinearProgressIndicator()
                } else if (bundledVoice && showPresets) {
                    val includeForcedAlignment = selectedPlan?.forcedAlignment == true
                    VoiceLanguageSetup(
                        remainingBytes = remaining,
                        availableBytes = { context.noBackupFilesDir.usableSpace },
                        selected = selectedPlan.takeUnless { choosePreset },
                        recognition = setupRecognition,
                        speech = preset?.let { backend.streamingModels[it.engine] },
                        installation = selectedInstall,
                        applying = setupApplying,
                        ready = modelsReady,
                        error = setupError,
                        recognitionLanguage = savedSetup.language,
                        replyLanguage = if (backend.backend == preset?.speechBackend) backend.synthesisProfile(savedSetup.synthesis).tag else null,
                        preparationMessage = backend.status,
                        forcedAlignmentModel = backend.pocketForcedAlignmentModel,
                        portugalModel = backend.pocketPortugalModel,
                        previewState = preview,
                        preview = {
                            stores?.kokoro?.let { store -> if (modelsReady) previewOwner.play(store, backend, savedSetup) }
                        },
                        stopPreview = previewOwner::stop,
                        plans = setupPlans,
                        recommended = recommended,
                        select = ::acceptPlan,
                        retry = ::retryPlan,
                        cancel = { VoicePluginInstall.cancel(context) },
                        advanced = ::openAdvanced,
                        report = onReportDownload
                    )
                    if (!setupApplying) {
                        VoiceSpeechRateSetting(savedSetup.rate) { next ->
                            previewOwner.stop()
                            voiceSettings.save(savedSetup.copy(rate = next))
                        }
                    }
                    if (preset == VoiceSetupPreset.MULTILINGUAL && !includeForcedAlignment) {
                        PocketForcedAlignmentModelCard(
                            backend.pocketForcedAlignmentModel,
                            enabled = backend.loaded && !setupApplying && !backend.removingPocketForcedAlignment,
                            install = backendOwner::installPocketForcedAlignmentModel,
                            cancel = backendOwner::cancelPocketForcedAlignmentModel,
                            remove = backendOwner::removePocketForcedAlignmentModel
                        )
                    }
                } else {
                    if (bundledVoice) {
                        androidx.compose.material3.TextButton(onClick = {
                            choosePreset = true
                            advancedSetup = false
                        }) { androidx.compose.material3.Text("Choose language support") }
                    } else {
                        androidx.compose.material3.Text(
                            if (voiceInstalled) {
                                "Voice Engine supports English recognition with Moonshine and spoken replies with Kokoro. Download the models below."
                            } else {
                                "Install Voice Engine from Plugin Marketplace to use Moonshine and Kokoro. Your downloaded models stay on this phone."
                            }
                        )
                        if (voiceInstalled) {
                            androidx.compose.material3.TextButton(onClick = {
                                backendOwner.selectBackend(VoiceSpeechBackend.CPU)
                                voiceSettings.save(VoiceRuntimeChoices.select(savedSetup, plugin = true))
                            }, enabled = backend.loaded) { androidx.compose.material3.Text("Use Moonshine and Kokoro") }
                        }
                        androidx.compose.material3.TextButton(onClick = {
                            voiceSettings.save(VoiceRuntimeChoices.select(savedSetup, plugin = false))
                        }) { androidx.compose.material3.Text("Use Android offline recognition with text replies") }
                    }
                    preferences?.let { saved ->
                        if (voiceInstalled) {
                            VoiceRecognitionModelChoices(
                                saved.recognitionModel,
                                saved.recognitionCompute,
                                saved.recognitionThreads,
                                saved.language,
                                { selected ->
                                    voiceAutomaticRecognitionCompute(selected, setupPlans?.get(VoiceSetupPreset.MULTILINGUAL))?.let { compute ->
                                        voiceSettings.save(saved.copy(recognitionModel = selected, recognitionCompute = compute, recognitionComputeAutomatic = true, recognitionBackend = VoiceRecognitionBackend.LOCAL_MOONSHINE))
                                    }
                                },
                                { selected -> voiceSettings.save(saved.copy(recognitionCompute = selected, recognitionComputeAutomatic = false)) },
                                { selected -> voiceSettings.save(saved.copy(recognitionThreads = selected)) },
                                automaticCompute = saved.recognitionComputeAutomatic,
                                selectAutomaticCompute = {
                                    voiceAutomaticRecognitionCompute(saved.recognitionModel, setupPlans?.get(VoiceSetupPreset.MULTILINGUAL))?.let { compute ->
                                        voiceSettings.save(saved.copy(recognitionCompute = compute, recognitionComputeAutomatic = true))
                                    }
                                },
                                automaticComputeReady = setupPlans != null
                            )
                        }
                        RecognitionLanguageChoice(saved.language, saved.recognitionBackend, saved.recognitionModel) { tag, engine ->
                            voiceSettings.save(saved.copy(language = tag, recognitionBackend = engine))
                        }
                        if (androidRecognition && !offlineService) androidx.compose.material3.Text("Android offline recognition is unavailable on this phone. Choose a local model that supports your recognition language.")
                        if (voiceInstalled && !androidRecognition && saved.recognitionModel in VoiceRuntimeChoices.recognition(bundledVoice) && saved.recognitionModel != VoiceRecognitionModel.MOONSHINE_TINY && recognition != null) {
                            LocalVoiceSetupCard(
                                recognition,
                                { voiceSettings.installRecognitionModel(recognitionConfiguration) },
                                { voiceSettings.cancelRecognitionModelInstall(recognitionConfiguration) },
                                { voiceSettings.removeRecognitionModel(recognitionConfiguration) },
                                showRemove = true,
                                model = saved.recognitionModel,
                                compute = saved.recognitionCompute
                            )
                        }
                        if (voiceInstalled && backend.backend.usesKokoroVoices) {
                            SynthesisLanguageChoices(saved.synthesis, backend.backend.usesKokoroVoices) {
                                val native = it.nativeVoice(saved.kokoroVoice)
                                voiceSettings.save(saved.copy(synthesis = it, kokoroVoice = native))
                            }
                        }
                    }
                    if (voiceInstalled) {
                        VoiceEntrySpeechSettings(backend, { selected ->
                            backendOwner.selectBackend(selected)
                            if (selected == VoiceSpeechBackend.PORTUGUESE_CPU) {
                                preferences?.let { voiceSettings.save(it.copy(replyLanguage = "pt-PT", replyLanguageExplicit = true, replyOutput = dev.chungjungsoo.gptmobile.data.voice.VoiceLanguageOutput.SPOKEN)) }
                            }
                        }, backendOwner::selectGateway)
                    }
                    if (bundledVoice && backend.backend == VoiceSpeechBackend.PORTUGUESE_CPU) {
                        VoiceChoice("Portuguese voice", backend.streamingVoiceId ?: dev.chungjungsoo.gptmobile.data.voice.PortugueseSpeechCatalog.DEFAULT_VOICE, dev.chungjungsoo.gptmobile.data.voice.PortugueseSpeechCatalog.choices, backendOwner::selectStreamingVoice, enabled = backend.loaded)
                        preferences?.let { saved -> VoicePortugueseProfileChoices(saved.portugueseProfile, { voiceSettings.save(saved.copy(portugueseProfile = it.normalized())) }) }
                        PortugueseSpeechModelCard(backend.portugueseModel, backend.loaded && !backend.removingPortugueseModel, backendOwner::installPortugueseModel, backendOwner::cancelPortugueseModel, backendOwner::removePortugueseModel)
                    }
                    if (voiceInstalled && moonshine != null && kokoro != null && defaultStreaming != null) {
                        val engine = backend.backend.streamingEngine()
                        val bundleSelected = bundledVoice && recognitionConfiguration.model == VoiceRecognitionModel.MOONSHINE_TINY && preferences?.spokenReplies != false && !backend.backend.isCompiledPocket && backend.backend != VoiceSpeechBackend.PORTUGUESE_CPU && (engine == null || engine == MediaPipeSpeechCatalog.DEFAULT_ENGINE)
                        if (bundledVoice && (installation.pending || bundleSelected)) {
                            androidx.compose.material3.TextButton(onClick = {
                                disableVoice()
                                navController.popBackStack()
                            }) { androidx.compose.material3.Text("Disable Voice mode") }
                            VoicePluginSetup(
                                moonshine,
                                kokoro,
                                defaultStreaming,
                                installation,
                                { stores?.let { VoicePluginInstall.start(context, it.kokoroVariant) } },
                                { VoicePluginInstall.cancel(context) }
                            ) {
                                VoicePluginInstall.refresh(context)
                                VoicePluginInstall.captureReportObservation(moonshine.status, kokoro.status, defaultStreaming.status)
                                onReportDownload()
                            }
                        } else if (recognitionConfiguration.model == VoiceRecognitionModel.MOONSHINE_TINY) {
                            LocalVoiceSetupCard(
                                moonshine,
                                voiceSettings::installLocalModel,
                                voiceSettings::cancelLocalModelInstall,
                                voiceSettings::removeLocalModel,
                                compact = true
                            )
                        }
                        if (!bundleSelected && (!bundledVoice || !installation.pending) && backend.backend in VoiceRuntimeChoices.speech(bundledVoice) && backend.factory.requiresKokoroAssets && preferences?.spokenReplies != false) {
                            val saved = preferences
                            KokoroPlaybackCard(
                                state = kokoro,
                                voice = saved?.kokoroVoice,
                                threads = saved?.kokoroThreads ?: dev.chungjungsoo.gptmobile.data.voice.VoiceCpuSchedulingPolicy.AUTO,
                                english = saved?.synthesis?.language?.startsWith("en") != false,
                                previewError = null,
                                selectThreads = { count -> saved?.let { voiceSettings.save(it.copy(kokoroThreads = count)) } },
                                install = voiceSettings::installKokoroModel,
                                cancel = voiceSettings::cancelKokoroInstall,
                                remove = voiceSettings::removeKokoroModel,
                                preview = {},
                                setup = true
                            )
                        }
                        if (bundledVoice && engine != null && !bundleSelected && preferences?.spokenReplies != false) {
                            StreamingVoiceModelCard(
                                engine = engine,
                                state = backend.streamingModels[engine],
                                standardPack = backend.streamingModels[MediaPipeSpeechEngine.KOKORO],
                                preparingNpuBase = backend.preparingNpuBase,
                                npuBaseError = backend.npuBaseError,
                                voiceId = backend.streamingVoiceId,
                                selectVoice = backendOwner::selectStreamingVoice,
                                enabled = backend.loaded,
                                install = backendOwner::installStreamingModel,
                                importCompiled = backendOwner::importSm8750Model,
                                cancel = backendOwner::cancelStreamingInstall,
                                remove = backendOwner::removeStreamingModel,
                                preview = {},
                                previewError = null,
                                setup = true
                            )
                            if (engine == MediaPipeSpeechEngine.POCKET_MULTILINGUAL) {
                                PocketForcedAlignmentModelCard(
                                    backend.pocketForcedAlignmentModel,
                                    enabled = backend.loaded && !backend.removingPocketForcedAlignment,
                                    install = backendOwner::installPocketForcedAlignmentModel,
                                    cancel = backendOwner::cancelPocketForcedAlignmentModel,
                                    remove = backendOwner::removePocketForcedAlignmentModel
                                )
                            }
                        }
                        if (bundledVoice && backend.backend.isCompiledPocket && preferences?.spokenReplies != false) {
                            PocketCompiledModelCard(
                                state = backend.compiledPocketModel,
                                captionState = backend.pocketCaptionModel,
                                forcedCaptionState = backend.pocketForcedAlignmentModel,
                                voiceId = backend.streamingVoiceId,
                                selectVoice = backendOwner::selectStreamingVoice,
                                enabled = backend.loaded && !backend.removingCompiledPocket,
                                install = backendOwner::installStreamingModel,
                                cancel = backendOwner::cancelStreamingInstall,
                                remove = backendOwner::removeStreamingModel,
                                setup = true
                            )
                        }
                    }
                }
            }
        )
    }
    composable(
        Route.VOICE_CHAT,
        arguments = listOf(
            navArgument("chatRoomId") { type = NavType.IntType },
            navArgument("enabledPlatforms") { defaultValue = "" },
            navArgument("voiceText") {
                type = NavType.BoolType
                defaultValue = false
            }
        ),
        enterTransition = { fadeIn(tween(280)) },
        exitTransition = { fadeOut(tween(220)) }
    ) {
        val voiceEntry = if (it.arguments?.getBoolean("voiceText") == true) VoiceChatEntry.TRANSCRIPT else VoiceChatEntry.NEW
        val conversation: dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModel = hiltViewModel()
        val room by conversation.chatRoom.collectAsStateWithLifecycle()
        val router: dev.chungjungsoo.gptmobile.presentation.ui.chat.ConversationRoutingViewModel = hiltViewModel()
        val routing by router.state.collectAsStateWithLifecycle()
        val availableConnections = routing?.let { current ->
            current.connections.filter { connection ->
                connection.type == dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionType.GITHUB &&
                    current.features.isToolPluginEnabled(dev.chungjungsoo.gptmobile.data.model.ToolPluginId.GITHUB) &&
                    current.features.isToolPluginEnabled(dev.chungjungsoo.gptmobile.data.model.ToolPluginId.connection(connection.connectionUid))
            }.map { it.connectionUid }.toSet()
        }.orEmpty()
        dev.chungjungsoo.gptmobile.presentation.ui.workspace.GitHubConversationApprovalHost(
            chatId = room.id,
            availableConnectionUids = availableConnections,
            requestedTaskId = null,
            onApprovalPendingChanged = conversation::bindGitHubApprovalPending,
            onReviewEvidenceAccess = { navController.navigate(Route.TOOL_CONNECTIONS) }
        ) { approvalContent ->
            VoiceChatScreen(
                model = conversation,
                entry = voiceEntry,
                onEnd = { navController.navigateUp() },
                onNavigateToLocalModels = { navController.navigate(Route.LOCAL_MODELS + "?marketplace=true") },
                onReviewEvidenceAccess = { navController.navigate(Route.TOOL_CONNECTIONS) },
                onProfileSettings = { uid -> navController.navigate(Route.PLATFORM_SETTINGS.replace("{platformUid}", android.net.Uri.encode(uid))) },
                onOpenConversation = { roomId, regenerate -> navController.navigate("chat_room/$roomId?regenerate=$regenerate") },
                bottomInteractionContent = approvalContent
            )
        }
    }
}

/** Model availability follows the selected engine; SDK packs never depend on native Kokoro. */
internal fun VoiceBackendSettings.speechModelReady(nativePlayback: LocalVoiceModelState?): Boolean =
    loaded && factory.isReady() && (!factory.requiresKokoroAssets || nativePlayback?.status == LocalVoiceModelStatus.READY)

internal fun voiceEntryModelsReady(recognition: LocalVoiceModelState?, nativePlayback: LocalVoiceModelState?, backend: VoiceBackendSettings, spokenReplies: Boolean = true, androidRecognitionAvailable: Boolean? = null): Boolean =
    (androidRecognitionAvailable ?: (recognition?.status == LocalVoiceModelStatus.READY)) && (!spokenReplies || backend.speechModelReady(nativePlayback))

/** Entry setup exposes engine selection before any speech model download is required. */
@Composable
internal fun VoiceEntrySpeechSettings(value: VoiceBackendSettings, selectBackend: (VoiceSpeechBackend) -> Unit, selectGateway: (String) -> Unit) {
    VoiceChoice(
        "Speech engine",
        value.backend.name,
        VoiceRuntimeChoices.speech(dev.chungjungsoo.gptmobile.RuntimePlugin.VOICE.bundled).map { it.name to it.label },
        { selectBackend(VoiceSpeechBackend.valueOf(it)) },
        enabled = value.loaded
    )
    if (value.backend == VoiceSpeechBackend.GATEWAY_CUDA) {
        VoiceChoice("Speech Gateway", value.gatewayUid, value.gateways.map { it.uid to it.name }, selectGateway, enabled = value.loaded)
    }
    androidx.compose.material3.Text(value.status, style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
}

@androidx.compose.runtime.Composable
internal fun VoicePluginSetup(
    recognition: dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelState,
    playback: dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelState,
    streaming: dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelState,
    installation: dev.chungjungsoo.gptmobile.data.voice.VoiceInstallState,
    onStart: () -> Unit,
    onCancel: () -> Unit,
    onReportDownload: () -> Unit = {}
) {
    val context = LocalContext.current
    val models = listOf(recognition, streaming, playback)
    val total = models.sumOf { it.totalBytes }
    val received = models.sumOf { it.downloadedBytes }
    val active = models.firstOrNull { it.status == LocalVoiceModelStatus.DOWNLOADING }
    val checking = models.any { it.status == LocalVoiceModelStatus.CHECKING }
    val message = models.firstNotNullOfOrNull { it.message }
    val accent = androidx.compose.material3.MaterialTheme.colorScheme.primary
    val ready = models.all { it.status == LocalVoiceModelStatus.READY }
    androidx.compose.material3.Text("Moonshine recognition · Pocket streaming · Native Kokoro")
    if (ready) {
        androidx.compose.material3.Text("Voice Chat plugin ready", color = accent)
    } else if (active == null && (installation.pending || checking)) {
        androidx.compose.material3.LinearProgressIndicator(color = accent)
        androidx.compose.material3.Text(
            if (checking) "Checking voice files…" else installation.waitingMessage(),
            color = accent
        )
        installation.elapsedMillis?.takeIf { it >= 30_000 && installation.pending }?.let {
            androidx.compose.material3.Text("${it / 1_000} seconds since this download was requested. Include Voice diagnostics if you report the delay.")
        }
        if (installation.pending) androidx.compose.material3.TextButton(onClick = onCancel) { androidx.compose.material3.Text("Cancel download") }
    } else if (active != null) {
        VoiceTransferProgress(active.transferStage, received, total)
        androidx.compose.material3.Text("${android.text.format.Formatter.formatShortFileSize(context, received)} of ${android.text.format.Formatter.formatShortFileSize(context, total)}")
        androidx.compose.material3.TextButton(onClick = onCancel) { androidx.compose.material3.Text("Cancel download") }
    } else {
        val remaining = models.filter { it.status != LocalVoiceModelStatus.READY }.sumOf { it.totalBytes }
        androidx.compose.material3.Text("Offline English voice bundle · ${android.text.format.Formatter.formatShortFileSize(context, remaining)}", color = accent)
        if (installation.failure != null && message == null) {
            androidx.compose.material3.Text(
                if (installation.failure == "WORK_NOT_FOUND") "Android no longer has this download. Start it again to resume verified files." else "Voice download could not start or finish. Tap to try again.",
                color = androidx.compose.material3.MaterialTheme.colorScheme.error
            )
        }
        message?.let { androidx.compose.material3.Text(it, color = androidx.compose.material3.MaterialTheme.colorScheme.error) }
        androidx.compose.material3.Button(onClick = onStart, enabled = !checking) {
            androidx.compose.material3.Text(if (message == null && installation.failure == null) "Download Voice Chat plugin" else "Resume download")
        }
    }
    if (!ready && (installation.pending || installation.failure != null || active != null || installation.phase == "COMPLETED")) {
        androidx.compose.material3.TextButton(onClick = onReportDownload) { androidx.compose.material3.Text("Report download problem") }
    }
}
