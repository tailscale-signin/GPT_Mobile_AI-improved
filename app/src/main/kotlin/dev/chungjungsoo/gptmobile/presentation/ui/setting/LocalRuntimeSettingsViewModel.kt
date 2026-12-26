package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.content.Context
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.RuntimePlugin
import dev.chungjungsoo.gptmobile.data.catalog.CatalogEntry
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.localmodel.resolveLocalModelSelection
import dev.chungjungsoo.gptmobile.data.localruntime.LocalAccelerators
import dev.chungjungsoo.gptmobile.data.localruntime.LocalRuntime
import dev.chungjungsoo.gptmobile.data.localruntime.QnnEnvironment
import dev.chungjungsoo.gptmobile.data.localruntime.removeModelFilesIfIdle
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.LocalRuntimeBackend
import dev.chungjungsoo.gptmobile.data.model.SpeculativeDecodingMode
import dev.chungjungsoo.gptmobile.data.repository.LocalModelRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@HiltViewModel
class LocalRuntimeSettingsViewModel @Inject constructor(
    private val repository: SettingRepository,
    private val runtime: LocalRuntime,
    private val models: LocalModelRepository,
    private val chatRepository: dev.chungjungsoo.gptmobile.data.repository.ChatRepository,
    private val comparison: dev.chungjungsoo.gptmobile.data.benchmark.LocalRuntimeBenchmarkSuite,
    private val benchmarkStore: dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkStore,
    @param:ApplicationContext private val context: Context
) : ViewModel() {
    val settings = repository.observeFeatureSettings().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppFeatureSettings())
    val backend = repository.observeLocalRuntimeBackend().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), LocalRuntimeBackend.DEFAULT)
    val profiles = repository.observePlatformV2s().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    private val _qnnAvailable = MutableStateFlow(false)
    val qnnAvailable = _qnnAvailable.asStateFlow()
    val comparisonProgress = comparison.progress
    val comparisonError = comparison.error
    val runtimeTrials = benchmarkStore.runtimeTrials
    val qualifications = benchmarkStore.runtimeQualifications
    val active = runtime.state
    val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
    val ramGb = runtime.deviceRamGb
    val soc = Build.SOC_MODEL.orEmpty()
    private val updates = Mutex()
    private val _hardware = MutableStateFlow(runtime.getHardwareState())
    val hardware = _hardware.asStateFlow()
    private val _status = MutableStateFlow<String?>(null)
    val status = _status.asStateFlow()
    private val _npuStatus = MutableStateFlow("Checking NPU prerequisites…")
    val npuStatus = _npuStatus.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()
    private val _optimizationPreview = MutableStateFlow<PhoneOptimizationPreview?>(null)
    internal val optimizationPreview = _optimizationPreview.asStateFlow()

    init {
        refresh()
        viewModelScope.launch { benchmarkStore.load() }
    }

    fun testLocalAssist() = perform {
        _status.value = chatRepository.testLocalAssist()
    }

    fun refresh() {
        if (!RuntimePlugin.LOCAL.bundled) {
            val installed = RuntimePlugin.LOCAL.available
            _qnnAvailable.value = installed && dev.chungjungsoo.gptmobile.data.localruntime.QualcommSocSupport.htpVersion(soc) != null
            _npuStatus.value = if (installed) "Local AI Engine checks the Qualcomm runtime when loading an NPU model." else RuntimePlugin.LOCAL.guidance
            return
        }
        viewModelScope.launch {
            _hardware.value = runtime.getHardwareState()
            try {
                val probe = withContext(Dispatchers.IO) { QnnEnvironment.initialize(context) }
                _qnnAvailable.value = probe.isReady
                _npuStatus.value = if (probe.isReady) {
                    "Prerequisites present · ${probe.processAbi} · QNN is not yet verified on this phone"
                } else {
                    probe.errorMessage ?: "NPU unavailable for this device or build"
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _npuStatus.value = "NPU prerequisites could not be checked; refresh to retry"
            }
        }
    }

    fun updateAssist(change: (dev.chungjungsoo.gptmobile.data.assist.LocalAssistPolicy) -> dev.chungjungsoo.gptmobile.data.assist.LocalAssistPolicy) = perform {
        repository.mutateFeatureSettings {
            val next = change(it.localAssistPolicy).validated()
            if (next != it.localAssistPolicy) dev.chungjungsoo.gptmobile.data.assist.AssistReadinessResolver.publish(dev.chungjungsoo.gptmobile.data.assist.AssistReadiness.CHECKING, "Selected helper changed; readiness requires verification", next.profileUid)
            it.copy(localAssistPolicy = next)
        }
    }
    fun pinProfile(profile: PlatformV2) = perform { repository.updatePlatformV2(profile.copy(isFavorite = !profile.isFavorite)) }
    fun duplicateProfile(profile: PlatformV2) = perform {
        val uid = java.util.UUID.randomUUID().toString()
        repository.addPlatformV2(profile.copy(id = 0, uid = uid, name = "${profile.name} (copy)", isFavorite = false))
        repository.mutateFeatureSettings { current ->
            current.localContextPreferences[profile.uid]?.let { preference -> current.copy(localContextPreferences = current.localContextPreferences + (uid to preference)) } ?: current
        }
    }
    suspend fun deleteModelSafely(id: String) {
        dev.chungjungsoo.gptmobile.data.localmodel.LocalModelDownloadPaths.requireValidPathSegments(id)
        val roots = listOfNotNull(context.filesDir, context.getExternalFilesDir(null)).map { java.io.File(it, "models/$id") }
        runtime.removeModelFilesIfIdle(roots) { models.deleteModel(id) }
    }
    fun deleteProfile(profile: PlatformV2) = perform { repository.deletePlatformV2(profile) }
    fun setMemoryReserve(value: Int) = perform { repository.mutateFeatureSettings { it.copy(localMemoryReserveMb = value.coerceIn(256, 4096)) } }

    fun selectBackend(value: LocalRuntimeBackend) = perform {
        require(value != LocalRuntimeBackend.QUALCOMM_QNN || _qnnAvailable.value) { "NPU is unavailable on this device" }
        repository.updateLocalRuntimeBackend(value)
    }
    fun prepareSelectedLocalModel(enabled: Boolean) = perform {
        repository.mutateFeatureSettings { it.copy(readiness = it.readiness.copy(prepareSelectedLocalModel = enabled)) }
    }
    fun updateTuning(
        threads: Int? = null,
        ggufBatch: Int? = null,
        ggufMicroBatch: Int? = null,
        ggufPromptThreads: Int? = null,
        cache: Boolean? = null,
        idle: Int? = null,
        fallback: Boolean? = null,
        speculative: SpeculativeDecodingMode? = null,
        nativeMetrics: Boolean? = null,
        assist: Boolean? = null,
        policy: dev.chungjungsoo.gptmobile.data.localruntime.LocalExecutionPolicy? = null
    ) = perform {
        updates.withLock {
            if (assist == true) {
                val selected = repository.getFeatureSettings().localAssistPolicy.profileUid
                require(repository.fetchPlatformV2s().any { it.uid == selected && it.enabled }) { "Select an available helper profile before enabling Local Assist." }
            }
            repository.mutateFeatureSettings { current ->
                current.copy(
                    localExecutionPolicy = policy ?: current.localExecutionPolicy,
                    localCpuThreads = threads?.coerceIn(0, cores) ?: current.localCpuThreads,
                    ggufBatchTokens = ggufBatch?.takeIf { it in setOf(64, 128, 256) } ?: current.ggufBatchTokens,
                    ggufMicroBatchTokens = ggufMicroBatch?.takeIf { it in setOf(64, 128, 256) } ?: current.ggufMicroBatchTokens,
                    ggufPromptThreads = ggufPromptThreads?.coerceIn(0, cores) ?: current.ggufPromptThreads,
                    localModelCache = cache ?: current.localModelCache,
                    localSpeculativeDecoding = speculative ?: current.localSpeculativeDecoding,
                    localNativeMetrics = nativeMetrics ?: current.localNativeMetrics,
                    localAssist = assist ?: current.localAssist,
                    localIdleMinutes = idle?.coerceIn(0, 60) ?: current.localIdleMinutes,
                    qnnAutomaticFallback = fallback ?: current.qnnAutomaticFallback
                )
            }
        }
        _status.value = "Saved. Performance changes apply to the next model load."
    }
    fun clearOptimizationPreview() {
        _optimizationPreview.value = null
    }

    fun prepareOptimization(uid: String, sustained: Boolean, compareProcessors: Boolean = false, workload: dev.chungjungsoo.gptmobile.data.localruntime.OptimizationWorkload = dev.chungjungsoo.gptmobile.data.localruntime.OptimizationWorkload.BALANCED) = perform {
        _optimizationPreview.value = null
        _hardware.value = runtime.getHardwareState()
        _status.value = "Checking the installed model and comparison settings…"
        val profile = repository.fetchPlatformV2s().first { it.uid == uid && it.enabled && it.compatibleType == ClientType.LITERT_LM }
        val selected = models.resolveLocalModelSelection(profile.model, profile.accelerator)
        val metadata = runtime.inspectModel(selected.path)
        val accelerator = LocalAccelerators.normalize(profile.accelerator)
        val base = dev.chungjungsoo.gptmobile.data.localruntime.LocalEngineSpec(
            modelPath = selected.path,
            accelerator = accelerator,
            maxTokens = metadata?.takeIf { !it.dynamicContext }?.contextTokens ?: minOf(metadata?.contextTokens ?: 2048, 4096),
            speculativeDecoding = false,
            nativeMetricsEnabled = true,
            tuningLocked = true
        )
        val backends = dev.chungjungsoo.gptmobile.data.localruntime.phoneOptimizationBackends(accelerator, metadata?.backends.orEmpty(), compareProcessors)
        val candidates = backends.flatMap { backend ->
            val candidate = base.copy(accelerator = backend)
            if (metadata?.backends?.contains("auto") == true) {
                val configurations = if (backend == "cpu") {
                    val counts = dev.chungjungsoo.gptmobile.data.localruntime.GgufCpuThreads.candidates(cores)
                    (counts.map { candidate.copy(cpuThreads = 4.coerceAtMost(cores), ggufPromptThreads = it) } + counts.map { candidate.copy(cpuThreads = it, ggufPromptThreads = 4.coerceAtMost(cores)) }).distinct()
                } else {
                    listOf(8, 16, 32).map { candidate.copy(ggufGpuLayers = it) }
                }
                return@flatMap configurations.map { spec -> dev.chungjungsoo.gptmobile.data.benchmark.LocalBenchmarkCandidate("${profile.name} / $backend / threads ${spec.cpuThreads ?: 0}:${spec.ggufPromptThreads ?: 0} / layers ${spec.ggufGpuLayers}", spec) }
            }
            val ordinary = dev.chungjungsoo.gptmobile.data.benchmark.LocalBenchmarkCandidate("${profile.name} / ${backend.uppercase()} / MTP off", candidate)
            if (metadata?.speculative == true && backend == "gpu") listOf(ordinary, dev.chungjungsoo.gptmobile.data.benchmark.LocalBenchmarkCandidate("${profile.name} / GPU / MTP requested", candidate.copy(speculativeDecoding = true))) else listOf(ordinary)
        }
        val bounded = dev.chungjungsoo.gptmobile.data.localruntime.boundedPhoneOptimizationCandidates(candidates.groupBy { it.spec.accelerator }.values.toList())
        check(bounded.isNotEmpty()) { "No compatible comparison candidates are available for this package." }
        val keys = bounded.map { candidate ->
            val sampler = if (candidate.spec.accelerator == "npu") "runtime_default" else "1|1.0|0.0"
            dev.chungjungsoo.gptmobile.data.localruntime.RuntimeEvidenceIdentity.key(context, candidate.spec, sampler)
        }
        _optimizationPreview.value = PhoneOptimizationPreview(PhoneOptimizationProfileBinding.from(profile), bounded, keys, sustained, candidates.size - bounded.size, workload)
        _status.value = "Setup checked. Review the processors, context and duration before starting."
    }

    fun startOptimization() = perform {
        val preview = checkNotNull(_optimizationPreview.value) { "Check the comparison setup first." }
        val current = repository.fetchPlatformV2s().firstOrNull { it.uid == preview.profile.uid && it.compatibleType == ClientType.LITERT_LM }
        check(current != null && PhoneOptimizationProfileBinding.from(current) == preview.profile) { "The selected profile changed. Check setup again before starting." }
        val resolved = models.resolveLocalModelSelection(current.model, current.accelerator)
        check(preview.candidates.all { java.io.File(it.spec.modelPath).canonicalPath == java.io.File(resolved.path).canonicalPath }) { "The installed model selection changed. Check setup again." }
        val hardware = runtime.getHardwareState().also { _hardware.value = it }
        check(hardware.telemetryAvailable) { "Device readings are unavailable: ${hardware.unavailableReadings.joinToString(", ")}. Refresh hardware before comparing." }
        check(hardware.allowsOptionalWork) { "Wait for stable temperature and battery headroom, then refresh hardware." }
        for ((index, candidate) in preview.candidates.withIndex()) {
            val sampler = if (candidate.spec.accelerator == "npu") "runtime_default" else "1|1.0|0.0"
            check(dev.chungjungsoo.gptmobile.data.localruntime.RuntimeEvidenceIdentity.key(context, candidate.spec, sampler) == preview.keys[index]) { "Model, firmware or runtime changed after setup. Check setup again." }
        }
        check(comparison.start(preview.candidates, preview.sustained)) { "Another benchmark is already running" }
        _status.value = "Comparison started. Completed measurements are saved; Stop remains available in the benchmark notification."
    }

    fun stopComparison() = comparison.stop()

    fun verifyProfile(uid: String) = perform {
        val profile = repository.fetchPlatformV2s().first { it.uid == uid && it.compatibleType == ClientType.LITERT_LM }
        val selected = models.resolveLocalModelSelection(profile.model, profile.accelerator)
        _status.value = "Verifying the installed model and selected backend…"
        val verified = runtime.tryRunExclusive {
            val probe = dev.chungjungsoo.gptmobile.data.localruntime.LocalEngineSpec(selected.path, LocalAccelerators.normalize(profile.accelerator), 2048, tuningLocked = true)
            allowVerification(probe)
            val metadata = inspectModel(selected.path)
            val maximum = minOf(metadata?.contextTokens ?: 2048, dev.chungjungsoo.gptmobile.data.localruntime.resolvedEngineMaxTokens(Int.MAX_VALUE, profile.accelerator.orEmpty(), null, "", deviceRamGb = runtime.deviceRamGb))
            val spec = probe.copy(maxTokens = metadata?.takeIf { !it.dynamicContext }?.contextTokens ?: contextForRequest(uid, selected.path, maximum))
            metadata?.validate(spec)
            allowVerification(spec)
            loadEngine(spec)
            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("LocalModel", "LOAD_VERIFICATION · outcome=PASSED · requested=${spec.accelerator} · effective=${loadedEngineSpec()?.accelerator ?: "unknown"} · inferenceQualified=false")
            true
        }
        _status.value = if (verified == true) "Model loaded successfully and is ready for a test response. Load verification alone does not qualify performance or NPU execution." else "Local model is busy. Try Verify load after the current response finishes."
    }

    fun clearRuntimeEvidence() = perform { benchmarkStore.clearRuntimeEvidence() }

    fun releaseIdleMemory() = perform {
        _status.value = if (runtime.unloadIfIdle(0L)) "Idle model memory released" else "No idle model to release; active responses are kept running"
    }
    fun createProfile(entry: CatalogEntry, onCreated: (String) -> Unit) = perform {
        RuntimePlugin.LOCAL.requireInstalled()
        val modelPath = checkNotNull(models.resolveDownloadedPath(entry.id)) { "Download this model first" }
        val capabilities = runtime.inspectModel(modelPath)
        val declared = capabilities?.backends.orEmpty()
        val inspected = if (declared.isEmpty()) {
            entry
        } else {
            entry.copy(
                supportedAccelerators = if (entry.supportedAccelerators.isEmpty()) declared.sorted() else entry.supportedAccelerators.filter { it in declared },
                socToModelFiles = if (entry.socToModelFiles.isEmpty() && "npu" in declared && !capabilities?.soc.isNullOrBlank()) {
                    mapOf(requireNotNull(capabilities?.soc) to dev.chungjungsoo.gptmobile.data.catalog.SocVariant(modelFile = java.io.File(modelPath).name, contextSize = capabilities?.contextTokens ?: entry.maxContextTokens))
                } else {
                    entry.socToModelFiles
                }
            )
        }
        val support = dev.chungjungsoo.gptmobile.data.catalog.LocalCatalogCompatibilityResolver.resolve(inspected, dev.chungjungsoo.gptmobile.BuildConfig.GENIEX_ENABLED, soc, installed = true)
        require(support.reasons.isEmpty()) { support.reasons.joinToString("; ") }
        dev.chungjungsoo.gptmobile.data.localmodel.LocalModelCompatibility.installedPackageIssue(entry.downloadUrl, modelPath)?.let { error("Blocked package: $it") }
        val existing = repository.fetchPlatformV2s().firstOrNull { it.compatibleType == ClientType.LITERT_LM && it.model == entry.id }
        if (existing != null) {
            onCreated(existing.uid)
            return@perform
        }
        check(LocalAccelerators.choices(inspected, soc).any { it.enabled }) { "This package does not match this phone. Choose a compatible download in the marketplace." }
        val profile = PlatformV2(
            name = entry.displayName,
            compatibleType = ClientType.LITERT_LM,
            model = entry.id,
            accelerator = LocalAccelerators.defaultFor(inspected, soc),
            maxTokens = minOf(entry.defaultConfig.maxTokens, capabilities?.contextTokens ?: entry.defaultConfig.maxTokens).coerceAtLeast(1),
            maxToolCalls = Int.MAX_VALUE,
            temperature = entry.defaultConfig.temperature,
            topP = entry.defaultConfig.topP,
            topK = entry.defaultConfig.topK,
            // Native tool support and the app prompt bridge are separate capabilities.
            // Explicit user denials on existing profiles are never migrated here.
            disableAllTools = false
        )
        repository.addPlatformV2(profile)
        _status.value = "AI profile created"
        onCreated(profile.uid)
    }
    private fun perform(block: suspend () -> Unit) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _status.value = error.message ?: "Could not apply this change. Please try again."
            } finally {
                _busy.value = false
            }
        }
    }
}
