package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.audit.AppAuditModelBenchmarkBinding
import dev.chungjungsoo.gptmobile.data.audit.AppAuditOptions
import dev.chungjungsoo.gptmobile.data.audit.AppAuditPlanEntry
import dev.chungjungsoo.gptmobile.data.audit.AppAuditSelectedModelServices
import dev.chungjungsoo.gptmobile.data.audit.AppAuditSourceInventory
import dev.chungjungsoo.gptmobile.data.audit.appAuditBenchmarkProfileHash
import dev.chungjungsoo.gptmobile.data.audit.writeAppAuditExport
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkBatch
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkEngineeringBudget
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkEngineeringExternalTransport
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkEngineeringLane
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkEngineeringOrdering
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkEngineeringPlan
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkEngineeringPreview
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkEngineeringRegistry
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkExecutionCoordinator
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkExecutionPolicy
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkMode
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkProgress
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkQueueItem
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkStore
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkConfigKey
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkEngineeringComparisons
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkHash
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkProfileConfigurationIssue
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkRetryBatch
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkSnapshot
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkSuite
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkTargetedRetestBatch
import dev.chungjungsoo.gptmobile.data.benchmark.replayManifestIssue
import dev.chungjungsoo.gptmobile.data.benchmark.requestCategoryFor
import dev.chungjungsoo.gptmobile.data.benchmark.retryCandidates
import dev.chungjungsoo.gptmobile.data.benchmark.supportsCurrentSuiteRetry
import dev.chungjungsoo.gptmobile.data.benchmark.withLedgerUsage
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.dao.AgentPersistenceDao
import dev.chungjungsoo.gptmobile.data.database.dao.AgentRunDao
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionType
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEventStatus
import dev.chungjungsoo.gptmobile.data.localruntime.LocalRuntime
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.excludesMemory
import dev.chungjungsoo.gptmobile.data.repository.ChatRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.security.DiagnosticRedactor
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class EverydayToolPerformance(val profileUid: String, val provider: String, val model: String, val completed: Int, val failed: Int) {
    val successPercent: Double? get() = (completed + failed).takeIf { it > 0 }?.let { 100.0 * completed / it }
}

@HiltViewModel
class ProfileBenchmarkViewModel @Inject internal constructor(
    private val settings: SettingRepository,
    private val chats: ChatRepository,
    private val store: BenchmarkStore,
    private val execution: BenchmarkExecutionCoordinator,
    private val runtime: LocalRuntime,
    database: ChatDatabaseV2,
    runDao: AgentRunDao,
    persistenceDao: AgentPersistenceDao,
    savedState: SavedStateHandle,
    @param:ApplicationContext private val context: Context,
    private val auditModels: AppAuditSelectedModelServices,
    private val externalBenchmarks: dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkEngineeringExternalExecutor,
    private val gatewayControls: dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlRepository,
    auditSources: Set<@JvmSuppressWildcards dev.chungjungsoo.gptmobile.data.audit.AppAuditProbeSource>
) : ViewModel() {
    private val auditPlugins = auditSources.filterIsInstance<dev.chungjungsoo.gptmobile.data.audit.AppAuditPluginProbeSource>().singleOrNull()
    private val mutableGatewayCheck = MutableStateFlow<AppAuditEntryPresentation?>(null)
    internal val gatewayCheck = mutableGatewayCheck.asStateFlow()
    private var gatewayCheckJob: kotlinx.coroutines.Job? = null

    internal fun openAuditGatewaySettings(entry: AppAuditPlanEntry, open: (String) -> Unit) {
        viewModelScope.launch {
            val uid = try {
                withContext(Dispatchers.IO) { auditPlugins?.gatewaySettingsProfile(entry) }
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                null
            }
            if (uid == null || profiles.value.none { it.uid == uid }) {
                mutableError.value = "This audit's Gateway binding has changed or is unavailable. Start a new audit to identify the current connection."
            } else {
                open(uid)
            }
        }
    }

    internal fun checkAuditGateway(entry: AppAuditPlanEntry) {
        val source = auditPlugins ?: return
        if (execution.isRunning ||
            gatewayCheckJob?.isActive == true ||
            entry.sourceId != source.sourceId ||
            entry.probeId != dev.chungjungsoo.gptmobile.data.audit.AppAuditPluginProbeSource.GATEWAY_CAPABILITIES
        ) {
            return
        }
        mutableGatewayCheck.value = AppAuditEntryPresentation(entry, null, active = true, includedInScore = false)
        gatewayCheckJob = viewModelScope.launch {
            val started = System.currentTimeMillis()
            var admitted = false
            fun unavailable(code: String) = dev.chungjungsoo.gptmobile.data.audit.AppAuditObservation(
                dev.chungjungsoo.gptmobile.data.audit.AppAuditOutcome.BLOCKED,
                code,
                stage = "gateway_capabilities",
                evidenceKind = dev.chungjungsoo.gptmobile.data.audit.AppAuditEvidenceKind.LIVE_METADATA,
                dispatchEvidence = if (admitted) dev.chungjungsoo.gptmobile.data.audit.AppAuditDispatchEvidence.UNKNOWN else dev.chungjungsoo.gptmobile.data.audit.AppAuditDispatchEvidence.NOT_DISPATCHED
            )
            val observation = try {
                withContext(Dispatchers.IO) {
                    kotlinx.coroutines.withTimeoutOrNull(15_000) {
                        source.execute(
                            entry.copy(selected = true),
                            dev.chungjungsoo.gptmobile.data.audit.AppAuditProbeContext(dev.chungjungsoo.gptmobile.data.audit.AppAuditLimits(maxNetworkProbes = 1)) {
                                check(!admitted)
                                admitted = true
                            }
                        )
                    }
                } ?: unavailable("PROBE_TIMEOUT")
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                unavailable("GATEWAY_CAPABILITY_UNAVAILABLE")
            }
            val finished = System.currentTimeMillis()
            mutableGatewayCheck.value = AppAuditEntryPresentation(
                entry,
                dev.chungjungsoo.gptmobile.data.audit.AppAuditResult(entry.id, observation, started, finished, (finished - started).coerceAtLeast(0), attempted = admitted),
                active = false,
                includedInScore = false
            )
        }
    }

    private data class QualificationSource(
        val profile: PlatformV2?,
        val gateway: PlatformV2?,
        val connection: dev.chungjungsoo.gptmobile.data.database.entity.ProviderConnection?,
        val installation: String?,
        val principal: String?,
        val grantRevision: Long?,
        val pairingBlocked: Boolean
    )

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    internal fun intelligenceScore(profile: PlatformV2) = combine(
        settings.observePlatformV2s(),
        settings.observeFeatureSettings(),
        settings.observeProviderConnections(),
        gatewayControls.states
    ) { available, features, connections, controls ->
        val selected = available.singleOrNull { it.uid == profile.uid && it.enabled && it.model == profile.model }
        val gatewayUid = features.githubProfileOverrides[profile.uid]?.engineeringGatewayProfileUid
        val control = gatewayUid?.let(controls::get)
        QualificationSource(
            selected,
            dev.chungjungsoo.gptmobile.data.github.engineeringGatewayProfile(available, gatewayUid),
            connections.singleOrNull { it.uid == selected?.providerConnectionUid },
            control?.snapshot?.installationId,
            control?.snapshot?.principalId,
            control?.snapshot?.revision,
            control?.snapshot?.role == "viewer" ||
                control?.revocationPending == true ||
                control?.phase in setOf(
                    dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlPhase.REVOKED,
                    dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlPhase.UNPAIRED,
                    dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlPhase.PAIRING
                )
        )
    }.distinctUntilChanged().transformLatest { source ->
        emit(GitHubQualificationRead())
        val selected = source.profile
        val gateway = source.gateway
        val result = when {
            selected == null -> GitHubQualificationRead(message = "The selected profile is unavailable.")
            gateway == null -> GitHubQualificationRead(message = "Select an enabled engineering Gateway for this profile in GitHub settings.")
            source.pairingBlocked -> GitHubQualificationRead(message = "The Gateway owner connection is unavailable.")
            !dev.chungjungsoo.gptmobile.data.github.GitHubAutonomousEngineeringPolicy.supportsSavedJobs(selected) ->
                GitHubQualificationRead(message = "This profile has no supported Gateway execution binding.")
            else -> try {
                val score = externalBenchmarks.intelligenceScore(selected, gateway)
                GitHubQualificationRead(score, if (score == null) "No saved production qualification matches this profile revision." else null)
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                GitHubQualificationRead(message = "The current Gateway could not verify a saved score for this profile.")
            }
        }
        emit(result)
    }.catch { failure ->
        if (failure is CancellationException) throw failure
        emit(GitHubQualificationRead(message = "The selected profile and Gateway settings could not be read."))
    }.flowOn(Dispatchers.IO)

    internal fun dismissAuditGatewayCheck() {
        gatewayCheckJob?.cancel()
        mutableGatewayCheck.value = null
    }

    val profiles = settings.observePlatformV2s().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    private val selectedUid = MutableStateFlow(savedState.get<String>("profileUid").orEmpty())
    val selected = combine(profiles, selectedUid) { list, uid -> list.firstOrNull { it.uid == uid } ?: list.firstOrNull() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    internal val selectedReasoningPreference = combine(selected, settings.observeFeatureSettings()) { profile, features ->
        profile?.let { selectedProfile ->
            selectedProfile.uid to dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPolicy.capture(
                selectedProfile.reasoning,
                features.profileReasoningPreferences[selectedProfile.uid],
                features.llamaReasoningModes[selectedProfile.uid].takeIf { selectedProfile.compatibleType == ClientType.LLAMA }
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    internal val scoreSnapshot = store.snapshot
    val history = store.history
    val batches = store.batches
    val engineeringComparisons = history.map(::benchmarkEngineeringComparisons)
        .flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val storageWarning = store.warning
    private val presentationCache = BenchmarkPresentationCache()
    internal val resultPresentations = combine(profiles, history, batches, scoreSnapshot) { list, runs, batches, snapshot ->
        val started = System.nanoTime()
        val results = benchmarkResultPresentations(list, runs, batches, snapshot?.rows.orEmpty(), presentationCache)
        store.recordResultPresentation(runs.maxByOrNull { it.startedAt }?.id, (System.nanoTime() - started).coerceAtLeast(0) / 1_000_000.0)
        results
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    internal val backendComparisons = history.map { runs -> dev.chungjungsoo.gptmobile.data.benchmark.benchmarkComparisonMatrix(runs).filter { row -> row.cells.any { it.status != dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkComparisonStatus.UNMEASURED } } }
        .flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val benchmarkSession = execution.sessionId
    val auditModelCandidates = profiles.map { list -> list.filter { benchmarkProfileConfigurationIssue(it) == null } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    private val mutableAuditLabelWarning = MutableStateFlow<String?>(null)
    val auditLabelWarning = mutableAuditLabelWarning.asStateFlow()
    private val connectionDao = database.toolConnectionDao()
    private val auditConnections = connectionDao.observeConnections()
        .onEach { mutableAuditLabelWarning.value = null }
        .catch {
            mutableAuditLabelWarning.value = "Current connection names could not be loaded. Historical target aliases and audit evidence remain available."
            emit(emptyList())
        }
    private val mutableEngineeringGitHubConnections = MutableStateFlow<List<ToolConnection>>(emptyList())
    val engineeringGitHubConnections = mutableEngineeringGitHubConnections.asStateFlow()

    init {
        viewModelScope.launch {
            auditConnections.collect { connections ->
                mutableEngineeringGitHubConnections.value = connections.filter { it.type == ToolConnectionType.GITHUB }
            }
        }
    }

    /** Retained selections are never replaced when a connection disappears. */
    fun refreshEngineeringGitHubConnections() {
        viewModelScope.launch {
            try {
                mutableEngineeringGitHubConnections.value = withContext(Dispatchers.IO) {
                    connectionDao.listConnections().filter { it.type == ToolConnectionType.GITHUB }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableEngineeringGitHubConnections.value = emptyList()
                mutableError.value = "Saved GitHub connections could not be refreshed. Reopen connection settings and retry."
            }
        }
    }

    internal val auditTargetNames = combine(profiles, auditConnections) { currentProfiles, connections ->
        appAuditCurrentTargetNames(currentProfiles.map { it.uid to it.name }, connections.map { it.connectionUid to it.name })
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())
    private val finishedRuns = history.map { runs -> runs.filter { it.finished } }.distinctUntilChanged()
    internal val retests = finishedRuns.map { dev.chungjungsoo.gptmobile.data.benchmark.benchmarkRetests(it) }
        .flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val scoreboardRuns = finishedRuns.map { runs -> runs.mapNotNull(dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkScoreboard::fromRun) }
        .flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val localEnvironment = combine(settings.observeLocalRuntimeBackend(), settings.observeFeatureSettings()) { backend, features ->
        "$backend|${features.localCpuThreads}|${features.localModelCache}|${features.qnnAutomaticFallback}|" +
            "${features.localSpeculativeDecoding}|${features.localNativeMetrics}|${features.localExecutionPolicy}|${dev.chungjungsoo.gptmobile.BuildConfig.LITERT_LM_VERSION}|${dev.chungjungsoo.gptmobile.BuildConfig.QAIRT_VERSION}"
    }.stateIn(viewModelScope, SharingStarted.Eagerly, "")
    val delegationSettings = settings.observeFeatureSettings().map { it.delegation.normalized() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, dev.chungjungsoo.gptmobile.data.model.ModelDelegationSettings())
    private val selectedBenchmarkUids = MutableStateFlow<Set<String>?>(null)
    private var preparedAuditModelBinding: AppAuditModelBenchmarkBinding? = null
    val benchmarkCandidates = profiles.map { list -> list.filter { benchmarkProfileConfigurationIssue(it) == null } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val selectedBenchmarks = combine(benchmarkCandidates, selectedBenchmarkUids) { list, selected ->
        val ids = selected ?: emptySet()
        ids.mapNotNull { uid -> list.firstOrNull { it.uid == uid } }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val delegateUid = MutableStateFlow("")
    private val selectedDelegateUids = MutableStateFlow<Set<String>?>(null)
    private val reviewerUid = MutableStateFlow<String?>(null)
    val benchmarkReviewers = combine(profiles, selected) { list, primary ->
        list.filter { it.enabled && !dev.chungjungsoo.gptmobile.data.delegation.DelegationPolicyResolver.sameModel(it, primary) && !it.excludesMemory() && it.model.isNotBlank() }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val pairedComparison = kotlinx.coroutines.flow.MutableStateFlow(false)
    val benchmarkReviewer = combine(benchmarkReviewers, reviewerUid, delegationSettings) { list, uid, config ->
        list.firstOrNull { it.uid == (uid ?: config.reviewerProfileUid) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    fun selectBenchmarkReviewer(profile: PlatformV2) {
        if (!execution.isRunning) reviewerUid.value = profile.uid
    }
    val delegates = combine(profiles, selected, benchmarkReviewer) { list, primary, reviewer ->
        list.filter {
            it.enabled &&
                it.model.isNotBlank() &&
                !dev.chungjungsoo.gptmobile.data.delegation.DelegationPolicyResolver.sameModel(it, primary) &&
                it.uid != reviewer?.uid &&
                !dev.chungjungsoo.gptmobile.data.delegation.DelegationPolicyResolver.sameModel(it, reviewer) &&
                !it.excludesMemory() &&
                !(primary?.compatibleType == ClientType.LITERT_LM && it.compatibleType == ClientType.LITERT_LM)
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val delegate = combine(delegates, delegateUid, delegationSettings) { list, uid, config ->
        list.firstOrNull { it.uid == uid.ifBlank { config.targetProfileUid } }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val selectedDelegates = combine(delegates, selectedDelegateUids, delegationSettings) { list, chosen, config ->
        val ids = chosen ?: setOf(config.targetProfileUid).filter { it.isNotBlank() }.toSet()
        ids.mapNotNull { uid -> list.firstOrNull { it.uid == uid } }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    private val mutableLegacyReport = MutableStateFlow<String?>(null)
    val legacyReport = mutableLegacyReport.asStateFlow()
    private val mutableProgress = execution.progressMutable
    val progress = mutableProgress.asStateFlow()
    private val mutableError = execution.errorMutable
    val error = mutableError.asStateFlow()
    private val mutableReady = MutableStateFlow(false)
    val ready = mutableReady.asStateFlow()
    private val mutableSetupInspection = MutableStateFlow<BenchmarkSetupInspection?>(null)
    internal val setupInspection = mutableSetupInspection.asStateFlow()
    private var setupInspectionJob: kotlinx.coroutines.Job? = null
    private val mutableDays = MutableStateFlow(30)
    val days = mutableDays.asStateFlow()

    private val instantReplayLedger = database.invocationDao()
    private val invocations = instantReplayLedger.statistics()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val activeRequests = invocations.map { requests -> requests.any { it.status == "RUNNING" } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val everyday = combine(invocations, profiles, days) { requests, list, range ->
        val since = if (range == 0) 0L else System.currentTimeMillis() - range.toLong() * 24 * 60 * 60 * 1000
        profilePerformance(requests.filter { it.kind != "benchmark" && !it.parentRunId.startsWith("benchmark-") && it.startedAt >= since }, list.associate { it.uid to it.name })
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val everydayTools = combine(runDao.observeRecent(10_000), persistenceDao.observeRecentToolEvents(10_000), days) { runs, events, range ->
        val since = if (range == 0) 0L else System.currentTimeMillis() / 1000 - range.toLong() * 24 * 60 * 60
        val byId = runs.associateBy { it.runId }
        events.filter { (it.startedAt ?: 0) >= since && it.status in setOf(ToolEventStatus.COMPLETED, ToolEventStatus.FAILED) && !dev.chungjungsoo.gptmobile.data.agent.ToolResultCheckpoint.waitingForUserChoice(it) }
            .mapNotNull { event -> byId[event.runId]?.let { Triple(it.profileUid, it.providerSnapshot, it.modelSnapshot) to event } }
            .groupBy({ it.first }, { it.second }).map { (key, tools) ->
                val failures = tools.count { it.isError || it.status == ToolEventStatus.FAILED }
                EverydayToolPerformance(key.first, key.second, key.third, tools.size - failures, failures)
            }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                mutableLegacyReport.value = context.getSharedPreferences("connection_doctor", Context.MODE_PRIVATE)
                    .getString("last_report", null)?.takeIf { it.startsWith("Benchmark v1") }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (error: Exception) {
                mutableError.value = "The legacy benchmark report could not be loaded. Current benchmark history remains available."
            }
        }
        viewModelScope.launch {
            combine(profiles, localEnvironment) { list, environment -> dev.chungjungsoo.gptmobile.data.benchmark.benchmarkEnrollment(list.filter { it.enabled }, environment) }.collect { enrollment ->
                try {
                    store.updateEnrollment(enrollment)
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    mutableError.value = "Could not update benchmark eligibility: ${safeMessage(error)}"
                }
            }
        }
        viewModelScope.launch {
            try {
                store.load()
                mutableError.value = store.loadWarning
                mutableReady.value = true
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                mutableError.value = "Could not load benchmark history: ${safeMessage(error)}"
            }
        }
    }

    fun select(profile: PlatformV2) {
        if (!execution.isRunning) {
            setupInspectionJob?.cancel()
            mutableSetupInspection.value = null
            preparedAuditModelBinding = null
            selectedUid.value = profile.uid
        }
    }

    /** Preparing a historical target only changes the reviewed queue selection; Run owns inference. */
    internal fun prepareAuditModelBenchmark(auditBatchId: String, entry: AppAuditPlanEntry, onPrepared: () -> Unit) {
        if (execution.isRunning || !mutableReady.value) return
        val audit = batches.value.singleOrNull { it.id == auditBatchId && it.mode == BenchmarkMode.APP_AUDIT }?.audit ?: return
        viewModelScope.launch {
            val binding = try {
                withContext(Dispatchers.IO) {
                    val uid = appAuditModelProfileUid(entry) ?: return@withContext null
                    val profile = settings.fetchPlatformV2s().singleOrNull { it.uid == uid } ?: return@withContext null
                    appAuditPrepareModelBenchmark(audit, entry, profile, auditModels::target)
                }
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                null
            }
            if (execution.isRunning || !mutableReady.value) return@launch
            val current = profiles.value.singleOrNull { it.uid == binding?.profileUid }
            if (binding == null || current == null || !current.enabled || current.model.isBlank() || binding.profileSnapshotHash != appAuditBenchmarkProfileHash(current)) {
                mutableError.value = "This audit's saved model configuration is unavailable or has changed. Review the intended profile and start a fresh audit before preparing its benchmark."
                return@launch
            }
            preparedAuditModelBinding = binding
            selectedUid.value = binding.profileUid
            selectedBenchmarkUids.value = setOf(binding.profileUid)
            mutableError.value = null
            onPrepared()
        }
    }

    fun toggleBenchmarkProfile(profile: PlatformV2) {
        if (execution.isRunning) return
        preparedAuditModelBinding = null
        val current = selectedBenchmarkUids.value ?: selectedBenchmarks.value.map { it.uid }.toSet()
        selectedBenchmarkUids.value = if (profile.uid in current) current - profile.uid else current + profile.uid
    }

    fun selectAllBenchmarks() {
        if (!execution.isRunning) {
            preparedAuditModelBinding = null
            selectedBenchmarkUids.value = benchmarkCandidates.value.map { it.uid }.toSet()
        }
    }

    fun clearBenchmarks() {
        if (!execution.isRunning) {
            preparedAuditModelBinding = null
            selectedBenchmarkUids.value = emptySet()
        }
    }

    fun selectDelegate(profile: PlatformV2) {
        if (!execution.isRunning) delegateUid.value = profile.uid
    }

    fun toggleDelegate(profile: PlatformV2) {
        if (execution.isRunning) return
        val current = selectedDelegateUids.value ?: selectedDelegates.value.map { it.uid }.toSet()
        selectedDelegateUids.value = if (profile.uid in current) current - profile.uid else current + profile.uid
    }

    fun selectAllDelegates() {
        if (!execution.isRunning) selectedDelegateUids.value = delegates.value.map { it.uid }.toSet()
    }

    fun clearDelegates() {
        if (!execution.isRunning) selectedDelegateUids.value = emptySet()
    }

    fun dismissError() {
        mutableError.value = null
    }

    fun selectRange(days: Int) {
        require(days in setOf(0, 7, 30))
        mutableDays.value = days
    }

    fun cancel() {
        execution.cancel()
    }

    fun delete(id: String) {
        if (execution.isRunning) return
        viewModelScope.launch {
            try {
                store.delete(id)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                mutableError.value = safeMessage(error)
            }
        }
    }

    val debugMode = settings.observeDebugMode().stateIn(viewModelScope, SharingStarted.Eagerly, false)
    private val mutableExporting = MutableStateFlow(false)
    val exporting = mutableExporting.asStateFlow()
    private val mutableExportNotice = MutableStateFlow<String?>(null)
    val exportNotice = mutableExportNotice.asStateFlow()
    private val mutableExportError = MutableStateFlow<String?>(null)
    val exportError = mutableExportError.asStateFlow()
    private val exportArtifacts = BenchmarkExportArtifactStore(directory = { File(context.noBackupFilesDir, "benchmark-exports") })
    private val mutableRetainedExport = MutableStateFlow<BenchmarkExportArtifact?>(null)
    internal val retainedExport = mutableRetainedExport.asStateFlow()

    init {
        viewModelScope.launch { restoreRetainedExport() }
    }

    private suspend fun restoreRetainedExport() {
        try {
            mutableRetainedExport.value = exportArtifacts.latest()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (mutableExportError.value == null) mutableExportError.value = "Saved export recovery could not be checked: ${safeMessage(failure)}"
        }
    }

    fun exportDestinationFailed(failure: Exception) {
        mutableExportNotice.value = null
        mutableExportError.value = "The system file picker could not be opened. Try again or choose another files app. ${safeMessage(failure)}"
    }

    fun exportDestinationCanceled() {
        mutableExportNotice.value = if (mutableRetainedExport.value == null) "Export canceled." else "Export canceled. Your complete retained export is still available to save."
    }

    fun dismissExportError() {
        mutableExportError.value = null
    }

    fun startDebugBenchmark() {
        if (debugMode.value) start(BenchmarkMode.FULL, diagnostics = true)
    }

    fun previewEngineeringBenchmark(
        lane: BenchmarkEngineeringLane,
        repeats: Int = 3,
        preset: String = "quick",
        allActions: Boolean = true,
        taskPack: String = "coding",
        externalTransport: BenchmarkEngineeringExternalTransport = BenchmarkEngineeringExternalTransport.GATEWAY
    ): BenchmarkEngineeringPreview = BenchmarkEngineeringRegistry.preview(lane, repeats, preset, allActions, taskPack, externalTransport)

    /** One frozen experiment; selected profile order stays unchanged unless counterbalancing is selected. */
    fun startEngineeringBenchmark(
        selectedProfileUids: List<String>,
        lane: BenchmarkEngineeringLane,
        repeats: Int = 3,
        ordering: BenchmarkEngineeringOrdering = BenchmarkEngineeringOrdering.SELECTED_ORDER,
        strictDeterministic: Boolean = false,
        preset: String = "quick",
        repositoryFullName: String? = null,
        baseSha: String? = null,
        taskPack: String = "coding",
        budget: BenchmarkEngineeringBudget? = null,
        externalTransport: BenchmarkEngineeringExternalTransport = BenchmarkEngineeringExternalTransport.GATEWAY,
        githubConnectionUid: String? = null,
        contextExperiment: dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkContextExperiment? = null
    ): Boolean {
        if (execution.isRunning || !mutableReady.value) return false
        if (selectedProfileUids.size !in 1..2 ||
            selectedProfileUids.distinct().size != selectedProfileUids.size ||
            repeats !in 1..10 ||
            preset !in setOf("quick", "standard", "deep") ||
            taskPack !in setOf("coding", "repository") ||
            (taskPack != "coding" && lane !in setOf(BenchmarkEngineeringLane.EXECUTABLE_CODING, BenchmarkEngineeringLane.LIVE_GITHUB))
        ) {
            mutableError.value = "Select one profile or exactly two distinct profiles and between one and ten repeats."
            return false
        }
        if (contextExperiment != null && (!contextExperiment.valid() || selectedProfileUids.size != 1 || lane !in setOf(BenchmarkEngineeringLane.EXECUTABLE_CODING, BenchmarkEngineeringLane.LIVE_GITHUB))) {
            mutableError.value = "Context experiments use one unchanged profile and an executable coding or Live GitHub lane."
            return false
        }
        val targets = selectedProfileUids.mapNotNull { uid -> profiles.value.singleOrNull { it.uid == uid && benchmarkProfileConfigurationIssue(it) == null } }
        if (targets.size != selectedProfileUids.size) {
            mutableError.value = "A selected profile is unavailable. Its replacement will not be selected automatically."
            return false
        }
        val repository = repositoryFullName?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val revision = baseSha?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (lane == BenchmarkEngineeringLane.LIVE_GITHUB &&
            (repository?.matches(Regex("[a-z0-9_.-]+/[a-z0-9_.-]+")) != true || revision?.matches(Regex("[0-9a-f]{40}")) != true)
        ) {
            mutableError.value = "Live GitHub requires an explicitly selected disposable repository and its exact 40-character base commit."
            return false
        }
        val connectionUid = githubConnectionUid?.trim()?.takeIf { it.isNotEmpty() && externalTransport == BenchmarkEngineeringExternalTransport.PHONE_GITHUB_ACTIONS }
        if (externalTransport == BenchmarkEngineeringExternalTransport.PHONE_GITHUB_ACTIONS &&
            (
                lane != BenchmarkEngineeringLane.LIVE_GITHUB ||
                    engineeringGitHubConnections.value.singleOrNull { it.connectionUid == connectionUid }?.let {
                        it.toolPolicy in setOf("ASK_WRITES", "TRUSTED") && !it.secretRef.isNullOrBlank()
                    } != true
                )
        ) {
            mutableError.value = "Direct GitHub Actions requires Live GitHub and an explicitly selected connected GitHub account with write permission."
            return false
        }
        val policy = dev.chungjungsoo.gptmobile.data.benchmark.githubAuditExecutionPolicy(strictDeterministic)
        val acceptedBudget = budget ?: BenchmarkEngineeringRegistry.defaultBudget(lane)
        if (!acceptedBudget.valid()) {
            mutableError.value = "Choose a valid task deadline, output allowance and repair budget; the model round limit must cover every permitted submission."
            return false
        }
        val cases = BenchmarkEngineeringRegistry.cases(lane, preset, taskPack = taskPack).map { it.copy(engineeringBudget = acceptedBudget) }
        if (cases.isEmpty()) {
            mutableError.value = "The selected engineering suite has no executable tasks in this build."
            return false
        }
        val id = UUID.randomUUID().toString()
        val plan = BenchmarkEngineeringPlan(
            id, lane, repeats, ordering, targets.map { it.uid },
            targets.associate { it.uid to benchmarkConfigKey(it, localEnvironment.value, policy) },
            BenchmarkEngineeringRegistry.manifestHash(cases), policy, acceptedBudget,
            dev.chungjungsoo.gptmobile.BuildConfig.APP_COMMIT,
            benchmarkHash(localEnvironment.value),
            benchmarkHash(listOf(lane, repository, revision, externalTransport, connectionUid, "isolated-fixture-only-v1").joinToString("|")),
            preset = preset, repositoryFullName = repository, baseSha = revision, taskPack = taskPack,
            externalTransport = externalTransport, githubConnectionUid = connectionUid.takeIf { externalTransport == BenchmarkEngineeringExternalTransport.PHONE_GITHUB_ACTIONS },
            contextExperiment = contextExperiment
        ).frozen()
        val batch = BenchmarkBatch(
            id = id, mode = BenchmarkMode.GITHUB_INTEGRATION, createdAt = System.currentTimeMillis(),
            items = BenchmarkEngineeringRegistry.queue(targets, plan),
            measurementVersion = 4, scoringVersion = 4,
            orderPolicy = if (ordering == BenchmarkEngineeringOrdering.COUNTERBALANCED) "paired-ab-ba-v1" else "selected-order-v1",
            caseManifest = cases, localEnvironment = localEnvironment.value, executionPolicy = policy,
            paired = targets.size == 2, engineeringPlan = plan,
            recoveryPolicy = "INDEPENDENT_CASES_AFTER_CONFIRMED_CLEANUP_V1"
        )
        mutableError.value = null
        mutableProgress.value = BenchmarkProgress(lane.label, "Saving frozen tasks and profile settings", 0, cases.size * batch.items.size)
        val accepted = execution.startBatch(batch) != null
        if (!accepted) {
            mutableProgress.value = null
            mutableError.value = "Another benchmark owns execution. This comparison has not been queued."
        }
        return accepted
    }

    /** Uses exactly the selected saved AI profile, never the active chat, a reviewer or another provider. */
    fun startGitHubToolAudit(profileUid: String, allActions: Boolean, strictDeterministic: Boolean = false): Boolean {
        if (execution.isRunning || !mutableReady.value) return false
        val target = profiles.value.singleOrNull {
            it.uid == profileUid && benchmarkProfileConfigurationIssue(it) == null
        }
        if (target == null) {
            mutableError.value = "Select a currently enabled AI profile for the GitHub tool audit."
            return false
        }
        val suite = dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkSuiteRegistry.githubAuditCases(allActions)
        if (suite.isEmpty()) {
            mutableError.value = "GitHub tool contracts are unavailable in this build."
            return false
        }
        val policy = dev.chungjungsoo.gptmobile.data.benchmark.githubAuditExecutionPolicy(strictDeterministic)
        val batch = BenchmarkBatch(
            id = UUID.randomUUID().toString(),
            mode = BenchmarkMode.GITHUB_INTEGRATION,
            createdAt = System.currentTimeMillis(),
            items = listOf(
                BenchmarkQueueItem(
                    0,
                    target.benchmarkSnapshot(),
                    UUID.randomUUID().toString(),
                    benchmarkConfigKey(target, localEnvironment.value, policy)
                )
            ),
            caseManifest = suite,
            localEnvironment = localEnvironment.value,
            executionPolicy = policy
        )
        mutableError.value = null
        mutableProgress.value = BenchmarkProgress(target.name, "Saving isolated GitHub tool audit", 0, suite.size)
        val started = execution.startBatch(batch) != null
        if (!started) {
            mutableProgress.value = null
            mutableError.value = "Another benchmark owns execution; the GitHub tool audit was not queued."
        }
        return started
    }

    fun startAppAudit(options: AppAuditOptions): Boolean {
        if (execution.isRunning || !mutableReady.value) return false
        mutableError.value = null
        mutableProgress.value = BenchmarkProgress("App audit", "Preparing accepted plan", 0, 0)
        val accepted = execution.startAudit(options)
        if (!accepted) {
            mutableProgress.value = null
            if (mutableError.value == null) mutableError.value = "The app audit could not be started. Check the saved benchmark state and try again."
        }
        return accepted
    }

    fun exportBenchmarks(uri: android.net.Uri, detailed: Boolean = false, retainedArtifactId: String? = null, auditBatchId: String? = null, includePrivateProfileDetails: Boolean = false) {
        if (mutableExporting.value) return
        mutableExporting.value = true
        mutableExportNotice.value = if (auditBatchId != null) "Preparing app audit evidence…" else "Preparing a complete benchmark export…"
        mutableExportError.value = null
        viewModelScope.launch {
            var artifact: BenchmarkExportArtifact? = null
            try {
                val prepared = if (retainedArtifactId != null) {
                    val retained = checkNotNull(exportArtifacts.find(retainedArtifactId)) { "The retained export is unavailable. Export the current benchmark data again." }
                    check(!retained.includesPrivateProfileDetails || includePrivateProfileDetails && settings.getDebugMode()) {
                        "Enable Debug Mode and confirm private details to save this retained export."
                    }
                    retained
                } else if (auditBatchId != null) {
                    val batch = checkNotNull(batches.value.firstOrNull { it.id == auditBatchId && it.mode == BenchmarkMode.APP_AUDIT && it.audit != null }) { "The saved app audit is unavailable. Run the audit again." }
                    exportArtifacts.prepare(false, BenchmarkExportContent.APP_AUDIT) { output ->
                        val inventory = try {
                            context.assets.open(AppAuditSourceInventory.assetPath)
                        } catch (_: IOException) {
                            null
                        }
                        if (inventory == null) writeAppAuditExport(output, batch) else inventory.use { writeAppAuditExport(output, batch, it) }
                    }
                } else {
                    check(!detailed || settings.getDebugMode()) { "Enable Debug Mode to export diagnostic benchmark data." }
                    exportArtifacts.prepare(detailed, includePrivateProfileDetails = includePrivateProfileDetails) { output ->
                        store.writeExport(output, detailed, includePrivateProfileDetails)
                    }
                }
                artifact = prepared
                mutableRetainedExport.value = prepared
                mutableExportNotice.value = if (prepared.content == BenchmarkExportContent.APP_AUDIT) "Saving app audit evidence…" else "Saving the complete benchmark export…"
                saveBenchmarkExportArtifact(exportArtifacts, prepared, settings::getDebugMode) { context.contentResolver.openOutputStream(uri, "wt") }
                mutableExportNotice.value = when (prepared.content) {
                    BenchmarkExportContent.APP_AUDIT -> "Exported the selected app audit, including partial coverage, measured score inputs and safe diagnostic evidence."
                    BenchmarkExportContent.INSTANT_REPLAY -> "Exported the Instant comparison observations."
                    else -> "Exported all stored benchmark runs, scores and runtime evidence."
                }
            } catch (cancelled: CancellationException) {
                mutableExportNotice.value = "Export interrupted. Any complete export is retained and can be saved again."
                throw cancelled
            } catch (failure: Exception) {
                mutableExportNotice.value = null
                mutableExportError.value = if (failure is BenchmarkExportIntegrityFailure) {
                    "The retained export could not be verified. Export the current benchmark data again; stored benchmark results are unchanged."
                } else if (artifact != null) {
                    "The export could not be saved to that destination. The complete export is retained in the app; choose Save retained export to try again. The destination may contain an incomplete file. ${safeMessage(failure)}"
                } else {
                    "Benchmark export could not be prepared. Stored benchmark results are unchanged. ${safeMessage(failure)}"
                }
            } finally {
                withContext(NonCancellable) { restoreRetainedExport() }
                mutableExporting.value = false
            }
        }
    }

    private val mutableInstantReplay = MutableStateFlow<dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkInstantReplayExport?>(null)
    internal val instantReplay = mutableInstantReplay.asStateFlow()

    /** Runs only after explicit confirmation in the diagnostics interface. */
    internal fun startInstantReplay(expectedProfileUid: String) {
        if (execution.isRunning ||
            !mutableReady.value ||
            !debugMode.value ||
            mutableExporting.value ||
            setupInspectionJob?.isActive == true ||
            gatewayCheckJob?.isActive == true ||
            preparedAuditModelBinding != null
        ) {
            return
        }
        val profile = selected.value?.takeIf { it.uid == expectedProfileUid && it.enabled }?.benchmarkSnapshot() ?: return
        if (!dev.chungjungsoo.gptmobile.data.agent.InstantParallelReader.supportsProfile(profile)) return
        benchmarkProfileConfigurationIssue(profile)?.let {
            mutableError.value = it
            return
        }
        val id = "instant-replay-" + UUID.randomUUID().toString()
        val fixture = dev.chungjungsoo.gptmobile.data.benchmark.InstantReplayDiagnosticFixture
        val samples = mutableListOf<dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkInstantReplaySample>()
        val report = dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkInstantReplayExport(
            id,
            dev.chungjungsoo.gptmobile.BuildConfig.APP_COMMIT,
            profile.compatibleType.name,
            profile.model,
            benchmarkConfigKey(profile, localEnvironment.value, BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1),
            4,
            emptyList()
        )
        val job = execution.launch(id) {
            check(settings.getDebugMode() && !settings.getFeatureSettings().spendBudget.enforced) {
                "Instant replay requires Debug Mode and an unrestricted benchmark budget."
            }
            check(profiles.value.any { it.enabled && it.benchmarkSnapshot() == profile }) { "The accepted profile changed. Start the comparison again." }
            mutableInstantReplay.value = report
            try {
                mutableProgress.value = BenchmarkProgress("Instant comparison", "Waiting for inference capacity", 0, 4)
                dev.chungjungsoo.gptmobile.data.localruntime.InferenceAdmission.benchmark(id, queueTimeoutMillis = 30_000L) {
                    dev.chungjungsoo.gptmobile.data.benchmark.runInstantReplayCampaign(
                        chats,
                        profile,
                        fixture.TASK,
                        fixture.evidence,
                        repeats = 2,
                        startWithDual = id.hashCode() % 2 == 0
                    ) { sample ->
                        samples.add(sample)
                        mutableInstantReplay.value = report.copy(samples = samples.toList(), complete = samples.size == 4)
                        mutableProgress.value = BenchmarkProgress("Instant comparison", "Completed trial ${samples.size} of 4", samples.size, 4)
                    }
                }
            } finally {
                if (samples.isNotEmpty()) {
                    withContext(NonCancellable) {
                        // Query the exact run, not the global recent-invocation cache.
                        val captured = samples.toList()
                        val metered = try {
                            kotlinx.coroutines.withTimeoutOrNull(5_000L) {
                                withContext(Dispatchers.IO) {
                                    captured.map { sample ->
                                        sample.withLedgerUsage(
                                            instantReplayLedger.forRun(sample.runId, sample.runId),
                                            profile.compatibleType.name,
                                            profile.model,
                                            profile.uid
                                        )
                                    }
                                }
                            }
                        } catch (failure: CancellationException) {
                            throw failure
                        } catch (_: Exception) {
                            null
                        }
                        // If accounting is unavailable, retain the timing and request identities.
                        val retained = report.copy(samples = metered ?: captured, complete = captured.size == 4)
                        mutableInstantReplay.value = retained
                        try {
                            val artifact = exportArtifacts.prepare(false, BenchmarkExportContent.INSTANT_REPLAY) { output ->
                                val json = dev.chungjungsoo.gptmobile.data.benchmark.benchmarkExportJson.encodeToString(
                                    dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkInstantReplayExport.serializer(),
                                    retained
                                )
                                output.write(json.toByteArray(Charsets.UTF_8))
                            }
                            mutableRetainedExport.value = artifact
                        } catch (failure: Exception) {
                            mutableError.value = "Instant comparison ran, but its export could not be retained. ${safeMessage(failure)}"
                        }
                    }
                }
            }
        }
        if (job == null) mutableError.value = "Another benchmark owns execution."
    }

    /** Metadata-only inspection. The runner still performs fresh authenticated admission and probes. */
    internal fun checkBenchmarkSetup(policy: BenchmarkExecutionPolicy) {
        if (execution.isRunning || !mutableReady.value) return
        val profile = selected.value ?: return
        val environment = localEnvironment.value
        val key = benchmarkConfigKey(profile, environment, policy)
        setupInspectionJob?.cancel()
        val observation = BenchmarkSetupInspection(profile.uid, key, policy)
        mutableSetupInspection.value = observation
        setupInspectionJob = viewModelScope.launch {
            val completed = try {
                val receipt = withContext(Dispatchers.IO) {
                    kotlinx.coroutines.withTimeout(30_000) {
                        val current = settings.fetchPlatformV2s().singleOrNull { it.uid == profile.uid }
                            ?: error("This profile is no longer available.")
                        check(benchmarkConfigKey(current, environment, policy) == key) { "The profile changed. Check its current setup again." }
                        val plan = benchmarkSuite(BenchmarkMode.STANDARD)
                        val schema = plan.firstNotNullOfOrNull { it.responseSchemaJson }
                        withContext(dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkRequestContext(policy, schema, readinessProbe = true, plannedRequestCategories = plan.map { it.requestCategoryFor(policy) }.toSet())) {
                            chats.benchmarkReadiness(current, plan.any { it.category == "tools" }, schema)
                        }
                    }
                }
                observation.copy(checking = false, observedAt = System.currentTimeMillis(), receipt = receipt)
            } catch (failure: kotlinx.coroutines.TimeoutCancellationException) {
                observation.copy(checking = false, observedAt = System.currentTimeMillis(), failure = "Setup checking timed out. No benchmark answers were requested; check the connection and try again.")
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                observation.copy(checking = false, observedAt = System.currentTimeMillis(), failure = safeMessage(failure))
            }
            if (mutableSetupInspection.value === observation) {
                mutableSetupInspection.value = completed.takeIf { selected.value?.uid == profile.uid && localEnvironment.value == environment }
            }
        }
    }

    /** An explicit repeat uses the frozen manifest with new request identities and fresh admission. */
    internal fun repeatStandardBenchmark(runId: String, quickRetest: Boolean = false, matchedMode: Boolean = false, reasoningTrial: Boolean = false) {
        if (execution.isRunning || !mutableReady.value || setupInspectionJob?.isActive == true) return
        val run = history.value.singleOrNull { it.id == runId } ?: return
        val profile = selected.value?.takeIf { it.uid == run.profileUid } ?: return
        val policy = run.executionPolicy ?: return
        val key = benchmarkConfigKey(profile, localEnvironment.value, policy)
        val previous = batches.value.singleOrNull { it.id == run.batchId }
        if (reasoningTrial) {
            if (quickRetest || matchedMode) return
            dev.chungjungsoo.gptmobile.data.benchmark.benchmarkReasoningRepeatProfileIssue(previous?.items?.singleOrNull { it.runId == run.id }?.profile, profile, localEnvironment.value)?.let {
                mutableError.value = it
                return
            }
        }
        benchmarkRepeatPlanIssue(run, previous, if (reasoningTrial) run.configKey else key)?.let {
            mutableError.value = it
            return
        }
        benchmarkProfileConfigurationIssue(profile)?.let {
            mutableError.value = it
            return
        }
        val batch = checkNotNull(previous)
        val nextPolicy = if (matchedMode) {
            if (quickRetest) return
            when (policy) {
                BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1 -> BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1
                BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1 -> BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1
                BenchmarkExecutionPolicy.PROFILE_SETTINGS_V1 -> return
            }
        } else {
            policy
        }
        val item = batch.items.single { it.runId == run.id }.copy(profile = profile.benchmarkSnapshot(), configKey = benchmarkConfigKey(profile, localEnvironment.value, nextPolicy))
        val repeated = benchmarkRetryBatch(batch, listOf(item), System.currentTimeMillis(), localEnvironment.value, nextPolicy).copy(
            setupMode = if (quickRetest) dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkSetupMode.QUICK_RETEST else dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkSetupMode.FULL_QUALIFICATION
        )
        mutableError.value = null
        if (execution.startBatch(repeated) == null) mutableError.value = "Another benchmark owns execution. The repeat has not been queued."
    }

    internal fun retestBlockedWorkloads(runId: String) {
        if (execution.isRunning || !mutableReady.value || setupInspectionJob?.isActive == true || preparedAuditModelBinding != null) return
        val source = history.value.singleOrNull { it.id == runId } ?: return
        val profile = selected.value?.takeIf { it.uid == source.profileUid } ?: return
        val previous = batches.value.singleOrNull { it.id == source.batchId } ?: return
        benchmarkProfileConfigurationIssue(profile)?.let {
            mutableError.value = it
            return
        }
        val next = try {
            benchmarkTargetedRetestBatch(source, previous, profile, System.currentTimeMillis(), localEnvironment.value)
        } catch (failure: IllegalArgumentException) {
            mutableError.value = safeMessage(failure)
            return
        }
        mutableError.value = null
        if (execution.startBatch(next) == null) mutableError.value = "Another benchmark owns execution. The targeted retest was not queued."
    }

    fun start(mode: BenchmarkMode, diagnostics: Boolean = false, executionPolicy: BenchmarkExecutionPolicy = BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1) {
        if (mode == BenchmarkMode.DELEGATION) {
            startDelegationBatch(BenchmarkMode.QUICK)
            return
        }
        val profile = selected.value ?: return
        startSelected(listOf(profile), mode, diagnostics, executionPolicy)
    }

    fun startStandardBatch(mode: BenchmarkMode, executionPolicy: BenchmarkExecutionPolicy = BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1) = startSelected(selectedBenchmarks.value, mode, executionPolicy = executionPolicy)

    /** Every pair of effort arms shares one accepted corpus; repeats rotate forms and starting order. */
    fun startEffortComparison(
        selection: dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkEffortReasoningSelection,
        repeats: Int,
        expectedPreference: dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPreference,
        expectedProfileUid: String
    ) {
        if (execution.isRunning || !mutableReady.value || setupInspectionJob?.isActive == true || preparedAuditModelBinding != null) return
        val profile = selected.value ?: return
        if (profile.uid != expectedProfileUid || repeats !in 1..dev.chungjungsoo.gptmobile.data.benchmark.BENCHMARK_EFFORT_MAX_REPEATS) return
        benchmarkProfileConfigurationIssue(profile)?.let {
            mutableError.value = it
            return
        }
        viewModelScope.launch {
            val features = settings.getFeatureSettings()
            if (execution.isRunning || !mutableReady.value || setupInspectionJob?.isActive == true || preparedAuditModelBinding != null || selected.value?.benchmarkSnapshot() != profile.benchmarkSnapshot()) return@launch
            val preference = dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPolicy.capture(
                profile.reasoning,
                features.profileReasoningPreferences[profile.uid],
                features.llamaReasoningModes[profile.uid].takeIf { profile.compatibleType == ClientType.LLAMA }
            )
            if (preference != expectedPreference) {
                mutableError.value = "The saved reasoning setting changed. Review the comparison selection and start again to accept it."
                return@launch
            }
            val comparisonId = UUID.randomUUID().toString()
            val seeds = dev.chungjungsoo.gptmobile.data.benchmark.benchmarkEffortRepeatSeeds(comparisonId, repeats, dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkIntelligenceFixtures.ROTATIONS)
            val corpora = seeds.map { seed ->
                dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkEffortCorpus(
                    seed,
                    dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkWorkloadPlanner.adapt(
                        dev.chungjungsoo.gptmobile.data.benchmark.benchmarkSuiteForVersion(dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkSuiteRegistry.VERSION, BenchmarkMode.STANDARD, seed),
                        contextTokens = null,
                        reserveTokens = 1280
                    )
                )
            }
            val cases = corpora.first().cases
            val previous = store.batches.value.count { it.items.any { item -> item.effortTrial != null && item.profile.uid == profile.uid } }
            val batch = dev.chungjungsoo.gptmobile.data.benchmark.benchmarkEffortComparisonBatch(
                profile,
                preference,
                localEnvironment.value,
                cases,
                System.currentTimeMillis(),
                id = comparisonId,
                startAt = previous % dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.standardLevels.size,
                reasoningSelection = selection,
                repeatCorpora = corpora
            )
            mutableError.value = null
            mutableProgress.value = BenchmarkProgress(profile.name, "Saving $repeats paired repeats (${batch.items.size} runs)", 0, cases.size * batch.items.size)
            if (execution.startBatch(batch) == null) {
                mutableProgress.value = null
                mutableError.value = "Another benchmark owns execution. The effort comparison was not queued."
            }
        }
    }

    private fun startSelected(targets: List<PlatformV2>, mode: BenchmarkMode, diagnostics: Boolean = false, executionPolicy: BenchmarkExecutionPolicy = BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1) {
        if (execution.isRunning || !mutableReady.value || setupInspectionJob?.isActive == true) return
        val auditBinding = preparedAuditModelBinding
        if (auditBinding != null && (targets.size != 1 || targets.single().uid != auditBinding.profileUid || appAuditBenchmarkProfileHash(targets.single()) != auditBinding.profileSnapshotHash)) {
            mutableError.value = "The prepared audit's selected model changed or is unavailable. Prepare that audit check again; no replacement profile was queued."
            return
        }
        if (targets.isEmpty()) {
            mutableError.value = "Select at least one AI model to benchmark."
            return
        }
        targets.firstNotNullOfOrNull { benchmarkProfileConfigurationIssue(it) }?.let { issue ->
            mutableError.value = issue
            return
        }
        if (mode in setOf(BenchmarkMode.CPU_EXPERIMENT, BenchmarkMode.PERFORMANCE) && targets.any { it.compatibleType != ClientType.LITERT_LM }) {
            mutableError.value = "${mode.label} requires only on-device model profiles."
            return
        }
        val batch = BenchmarkBatch(
            id = UUID.randomUUID().toString(),
            mode = mode,
            createdAt = System.currentTimeMillis(),
            items = targets.mapIndexed { ordinal, profile -> BenchmarkQueueItem(ordinal, profile.benchmarkSnapshot(), UUID.randomUUID().toString(), benchmarkConfigKey(profile, localEnvironment.value, executionPolicy), auditModelBinding = auditBinding) },
            localEnvironment = localEnvironment.value,
            diagnosticMode = diagnostics && debugMode.value,
            executionPolicy = executionPolicy
        )
        mutableError.value = null
        mutableProgress.value = BenchmarkProgress("Benchmark queue", "Saving selection", 0, targets.size * benchmarkSuite(mode).size)
        if (execution.startBatch(batch) == null) mutableProgress.value = null
    }

    fun startDelegationBatch(plan: BenchmarkMode) {
        if (execution.isRunning || !mutableReady.value) return
        val primary = selected.value ?: return
        val helpers = selectedDelegates.value
        if (helpers.isEmpty()) {
            mutableError.value = "Select at least one delegate to benchmark."
            return
        }
        val reviewer = benchmarkReviewer.value
        (listOf(primary) + helpers + listOfNotNull(reviewer)).firstNotNullOfOrNull { benchmarkProfileConfigurationIssue(it) }?.let { issue ->
            mutableError.value = issue
            return
        }
        val paired = pairedComparison.value
        val config = dev.chungjungsoo.gptmobile.data.benchmark.delegationBenchmarkSettings(reviewer?.uid.orEmpty()).copy(taskPlan = if (paired) delegationSettings.value.taskPlan else dev.chungjungsoo.gptmobile.data.delegation.DelegationTaskPlan())
        val batch = BenchmarkBatch(
            UUID.randomUUID().toString(), BenchmarkMode.DELEGATION, System.currentTimeMillis(),
            helpers.mapIndexed { ordinal, helper -> BenchmarkQueueItem(ordinal, helper.benchmarkSnapshot(), UUID.randomUUID().toString(), benchmarkConfigKey(primary, localEnvironment.value)) },
            delegationPrimary = primary.benchmarkSnapshot(), delegationReviewer = reviewer?.benchmarkSnapshot(), delegationSettings = config,
            delegationPlan = plan, paired = paired, localEnvironment = localEnvironment.value
        )
        mutableProgress.value = BenchmarkProgress(primary.name, "Saving delegation selection", 0, helpers.size * dev.chungjungsoo.gptmobile.data.benchmark.delegationBenchmarkSuite(plan, paired).size)
        if (execution.startBatch(batch) == null) mutableProgress.value = null
    }

    fun skipProfile() = execution.skipProfile()
    fun resumeRemaining(batchId: String) {
        if (!execution.isRunning) execution.resumeBatch(batchId)
    }

    fun runFailedWithCurrentSuite(batchId: String) = retryFailed(batchId, currentSuite = true)

    internal fun repairStandardBenchmark(runId: String) {
        val run = history.value.singleOrNull { it.id == runId && it.mode == BenchmarkMode.STANDARD } ?: return
        if (selected.value?.uid != run.profileUid) return
        val batch = batches.value.singleOrNull { it.id == run.batchId && it.mode == run.mode } ?: return
        if (!batch.supportsCurrentSuiteRetry() || batch.items.singleOrNull { it.runId == runId }?.profile?.uid != run.profileUid) return
        retryFailedSelection(batch.id, currentSuite = true, onlyRunId = runId)
    }

    fun retryFailed(batchId: String, requestedPolicy: BenchmarkExecutionPolicy? = null, currentSuite: Boolean = false) = retryFailedSelection(batchId, requestedPolicy, currentSuite)

    private fun retryFailedSelection(batchId: String, requestedPolicy: BenchmarkExecutionPolicy? = null, currentSuite: Boolean = false, onlyRunId: String? = null) {
        if (execution.isRunning || !mutableReady.value || setupInspectionJob?.isActive == true) return
        val previous = batches.value.firstOrNull { it.id == batchId } ?: return
        if (previous.effortComparisonPlan != null || previous.items.any { it.effortTrial != null }) {
            mutableError.value = "Use Compare Instant–PRO to accept a fresh paired effort experiment. Resume an unfinished comparison from its saved queue."
            return
        }
        if (currentSuite && !previous.supportsCurrentSuiteRetry()) {
            mutableError.value = "Start this audit from its own controls to accept a new plan. The saved experiment remains available."
            return
        }
        previous.engineeringPlan?.let { plan ->
            // A manual retest is a new experiment. It cannot replace only the losing side of an old pair.
            startEngineeringBenchmark(
                plan.profileUids, plan.lane, plan.repeats, plan.ordering,
                (requestedPolicy ?: plan.executionPolicy) == BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1, plan.preset, plan.repositoryFullName, plan.baseSha, plan.taskPack, plan.budget, plan.externalTransport, plan.githubConnectionUid
            )
            return
        }
        if (!currentSuite) {
            previous.replayManifestIssue()?.let { issue ->
                mutableError.value = "$issue The saved suite cannot be replayed. " +
                    if (previous.supportsCurrentSuiteRetry()) "Choose Run current suite to start a new linked experiment." else "Start a new audit from its own controls."
                return
            }
        }
        val now = System.currentTimeMillis()
        val policy = requestedPolicy ?: previous.executionPolicy ?: BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1
        val currentProfiles = profiles.value.associateBy { it.uid }
        val failed = previous.retryCandidates(now, onlyRunId).mapNotNull { item ->
            val current = currentProfiles[item.profile.uid]?.takeIf { benchmarkProfileConfigurationIssue(it) == null } ?: return@mapNotNull null
            if (item.auditModelBinding != null && appAuditBenchmarkProfileHash(current) != item.auditModelBinding.profileSnapshotHash) return@mapNotNull null
            item.copy(profile = current.benchmarkSnapshot(), configKey = benchmarkConfigKey(current, localEnvironment.value, policy))
        }
        if (failed.isEmpty()) {
            mutableError.value = "No failed profile is eligible for a new run. Check the selected profile and any recorded cooldown."
            return
        }
        val next = try {
            benchmarkRetryBatch(previous, failed, now, localEnvironment.value, policy, currentSuite)
        } catch (failure: IllegalArgumentException) {
            mutableError.value = safeMessage(failure)
            return
        }
        mutableError.value = null
        if (execution.startBatch(next) == null) mutableError.value = "Another benchmark owns execution. This retest has not been queued."
    }

    fun moveSelectedProfile(uid: String, offset: Int) {
        if (execution.isRunning) return
        val ordered = selectedBenchmarks.value.map { it.uid }.toMutableList()
        val index = ordered.indexOf(uid)
        val destination = index + offset
        if (index < 0 || destination !in ordered.indices) return
        ordered.add(destination, ordered.removeAt(index))
        selectedBenchmarkUids.value = ordered.toSet()
    }

    private fun safeMessage(error: Exception) = DiagnosticRedactor.redact(error.message ?: "Unknown error").take(500)
}
