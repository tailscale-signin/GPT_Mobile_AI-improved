package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.agent.tool.AgentToolResolver
import dev.chungjungsoo.gptmobile.data.agent.tool.EffectiveSearchEngine
import dev.chungjungsoo.gptmobile.data.agent.tool.namespaceMcpToolName
import dev.chungjungsoo.gptmobile.data.catalog.CatalogEntry
import dev.chungjungsoo.gptmobile.data.context.LlamaReasoningOptions
import dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPolicy
import dev.chungjungsoo.gptmobile.data.database.dao.ToolConnectionDao
import dev.chungjungsoo.gptmobile.data.database.entity.BuiltInAgentTool
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ProviderConnection
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionType
import dev.chungjungsoo.gptmobile.data.localmodel.LocalModelStatus
import dev.chungjungsoo.gptmobile.data.localruntime.AcceleratorOption
import dev.chungjungsoo.gptmobile.data.localruntime.LocalAccelerators
import dev.chungjungsoo.gptmobile.data.localruntime.localSamplingDefaults
import dev.chungjungsoo.gptmobile.data.localruntime.resolvedEngineMaxTokens
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.FreeAiProvider
import dev.chungjungsoo.gptmobile.data.model.ProfileBehaviorSettings
import dev.chungjungsoo.gptmobile.data.model.ProfileLabel
import dev.chungjungsoo.gptmobile.data.model.SamplingCreativity
import dev.chungjungsoo.gptmobile.data.model.SearchSafeSearch
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.ToolServiceCatalog
import dev.chungjungsoo.gptmobile.data.model.WebSearchOptions
import dev.chungjungsoo.gptmobile.data.model.WebSourcePreset
import dev.chungjungsoo.gptmobile.data.model.collectReusableProfileLabels
import dev.chungjungsoo.gptmobile.data.model.encodeProfileLabels
import dev.chungjungsoo.gptmobile.data.model.parseProfileLabels
import dev.chungjungsoo.gptmobile.data.network.gateway.PairedMarketplaceSync
import dev.chungjungsoo.gptmobile.data.repository.LocalModelRepository
import dev.chungjungsoo.gptmobile.data.repository.ModelCatalogRepository
import dev.chungjungsoo.gptmobile.data.repository.OllamaServerRepository
import dev.chungjungsoo.gptmobile.data.repository.OpenRouterCreditsRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.ToolBindingSelection
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import dev.chungjungsoo.gptmobile.di.DeviceRamGb
import dev.chungjungsoo.gptmobile.di.DeviceSocModel
import dev.chungjungsoo.gptmobile.presentation.ui.setup.DownloadedLocalModelOption
import dev.chungjungsoo.gptmobile.util.runSuspendCatching
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

@HiltViewModel
class PlatformSettingViewModel @Inject constructor(
    private val settingRepository: SettingRepository,
    toolConnectionDao: ToolConnectionDao,
    secretVault: SecretVault,
    private val agentToolResolver: AgentToolResolver,
    private val modelCatalogRepository: ModelCatalogRepository,
    private val localModelRepository: LocalModelRepository,
    @param:DeviceSocModel private val deviceSocModel: String,
    @param:DeviceRamGb private val deviceRamGb: Long = 8L,
    private val openRouterCreditsRepository: OpenRouterCreditsRepository = OpenRouterCreditsRepository(),
    private val ollamaServerRepository: OllamaServerRepository = OllamaServerRepository(),
    savedStateHandle: SavedStateHandle,
    private val freeToolConsent: dev.chungjungsoo.gptmobile.data.permissions.FreeModelToolConsentStore? = null,
    private val nativeMarketplaceRegistry: dev.chungjungsoo.gptmobile.data.marketplace.NativeMarketplaceRegistry? = null,
    private val reasoningCapabilities: dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityRepository? = null,
    private val paired: PairedMarketplaceSync? = null
) : ViewModel() {
    private val toolConnectionRepository = ToolConnectionRepository(toolConnectionDao, secretVault)

    val platformUid: String = checkNotNull(savedStateHandle["platformUid"])

    val ultraProfiles = settingRepository.observePlatformV2s().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val featureSettings = settingRepository.observeFeatureSettings().stateIn(viewModelScope, SharingStarted.Eagerly, dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings())
    val pluginInstallations: StateFlow<Map<String, dev.chungjungsoo.gptmobile.data.marketplace.NativePluginInstallation>> = nativeMarketplaceRegistry?.state ?: MutableStateFlow(emptyMap())
    val effectiveSearchInventory = MutableStateFlow<List<dev.chungjungsoo.gptmobile.data.agent.tool.EffectiveSearchEngine>>(emptyList())
    private val _searchTests = MutableStateFlow(SearchTestProgress())
    internal val searchTests = _searchTests.asStateFlow()
    private var searchTestJob: Job? = null
    private var searchLearningResetJob: Job? = null
    private val _searchLearningResetting = MutableStateFlow(false)
    internal val searchLearningResetting = _searchLearningResetting.asStateFlow()
    private val _searchLearningMessage = MutableStateFlow<String?>(null)
    internal val searchLearningMessage = _searchLearningMessage.asStateFlow()

    internal fun resetLearnedSearchPreferences() {
        if (searchLearningResetJob?.isActive == true) return
        searchLearningResetJob = viewModelScope.launch {
            _searchLearningResetting.value = true
            _searchLearningMessage.value = null
            try {
                dev.chungjungsoo.gptmobile.data.research.SearchPerformanceLearning.reset()
                _searchLearningMessage.value = "Learned preferences reset. New searches will build fresh observations."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _searchLearningMessage.value = "Unable to reset learned preferences. Please try again."
            } finally {
                _searchLearningResetting.value = false
            }
        }
    }

    internal fun stopSearchTests() {
        searchTestJob?.cancel()
    }

    internal fun testSelectedSearchEngines(approved: List<EffectiveSearchEngine>) {
        if (searchTestJob?.isActive == true) return
        val selected = approved.filter { it.authorized && it in effectiveSearchInventory.value }
        if (selected.isEmpty()) return
        searchTestJob = viewModelScope.launch {
            _searchTests.value = SearchTestProgress(running = true)
            fun record(line: String) = _searchTests.update { it.copy(rows = it.rows + line) }
            try {
                testApprovedEngines(
                    agentToolResolver,
                    platformUid,
                    selected,
                    safeSearch = {
                        settingRepository.getFeatureSettings().pluginExecution[ToolPluginId.WEB_SEARCH]?.searchSafeSearch ?: SearchSafeSearch.MODERATE
                    },
                    report = ::record
                )
            } catch (cancelled: CancellationException) {
                record("Remaining tests cancelled.")
                throw cancelled
            } catch (_: Exception) {
                record("Could not load the approved engines. Refresh inventory and retry.")
            } finally {
                _searchTests.update { it.copy(running = false) }
            }
        }
    }

    internal fun saveWebDefaults(options: WebSearchOptions, presets: List<WebSourcePreset>, onComplete: (Boolean) -> Unit) {
        viewModelScope.launch {
            val saved = runSuspendCatching {
                val defaults = options.forProfile()
                require(defaults.validationError() == null)
                require(
                    presets.size <= 20 &&
                        presets.all {
                            it.name.isNotBlank() &&
                                it.name.length <= 40 &&
                                it.domains.isNotEmpty() &&
                                it.applyTo(WebSearchOptions()).normalized().validationError() == null
                        }
                )
                behaviorMutex.withLock {
                    settingRepository.mutateFeatureSettings { current ->
                        val before = current.profileBehavior[platformUid] ?: ProfileBehaviorSettings()
                        val updated = before.copy(webSearch = defaults, webSearchPresets = presets)
                        current.copy(profileBehavior = current.profileBehavior + (platformUid to updated))
                    }
                }
            }
            onComplete(saved.isSuccess)
        }
    }

    fun refreshSearchInventory() {
        viewModelScope.launch {
            try {
                effectiveSearchInventory.value = agentToolResolver.effectiveSearchInventory(platformUid)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                effectiveSearchInventory.value = listOf(dev.chungjungsoo.gptmobile.data.agent.tool.EffectiveSearchEngine("unavailable", "Search inventory", false, "Could not resolve settings; refresh to retry"))
            }
        }
    }

    fun setUltraIntelligenceEnabled(enabled: Boolean) {
        viewModelScope.launch { settingRepository.mutateFeatureSettings { it.copy(ultraIntelligenceEnabled = enabled) } }
    }

    private val behaviorMutex = kotlinx.coroutines.sync.Mutex()

    fun updateProfileBehavior(transform: (dev.chungjungsoo.gptmobile.data.model.ProfileBehaviorSettings) -> dev.chungjungsoo.gptmobile.data.model.ProfileBehaviorSettings) {
        viewModelScope.launch {
            behaviorMutex.lock()
            try {
                settingRepository.mutateFeatureSettings { current ->
                    val previous = current.profileBehavior[platformUid] ?: dev.chungjungsoo.gptmobile.data.model.ProfileBehaviorSettings()
                    val value = transform(previous).normalized()
                    val updated = current.copy(profileBehavior = current.profileBehavior + (platformUid to value))
                    if (value.crawlersEnabled == previous.crawlersEnabled) updated else updated.withToolPluginEnabled(ToolPluginId.CRAWLERS, value.crawlersEnabled)
                }
            } finally {
                behaviorMutex.unlock()
            }
        }
    }

    fun setProfileServiceEnabled(serviceId: String, enabled: Boolean, mcpConnectionUids: Set<String> = emptySet()) {
        viewModelScope.launch {
            behaviorMutex.lock()
            try {
                val latest = settingRepository.getFeatureSettings()
                if (enabled && !latest.sharedPluginSwitch(serviceId)) check(latest.isToolPluginEnabled(serviceId)) { "Enable the service in Plugins & Tools first." }
                if (enabled && latest.isToolPluginEnabled(serviceId) && mcpConnectionUids.isNotEmpty()) {
                    val bindings = toolConnectionRepository.listBindingsByProfile(platformUid)
                    val connections = toolConnectionRepository.listConnections()
                    val selected = bindings.mapNotNull { binding ->
                        binding.connectionUid?.takeIf { uid -> connections.any { it.connectionUid == uid && it.type == ToolConnectionType.MCP } }
                            ?.let { ToolBindingSelection(it, binding.toolName) }
                    }.toMutableSet()
                    val freeProfile = platformState.value?.compatibleType == ClientType.FREE
                    if (!freeProfile) {
                        connections.filter { it.connectionUid in mcpConnectionUids && it.type == ToolConnectionType.MCP }.forEach { connection ->
                            if (selected.none { it.connectionUid == connection.connectionUid } && latest.isToolPluginEnabled(dev.chungjungsoo.gptmobile.data.model.ToolPluginId.connection(connection.connectionUid))) {
                                agentToolResolver.discoverMcpTools(connection, awaitCompletion = true).forEach { selected += ToolBindingSelection(connection.connectionUid, it.name) }
                            }
                        }
                        toolConnectionRepository.replaceMcpToolBindings(platformUid, selected.toList())
                        _toolBindingState.update { it.copy(selectedMcpTools = selected) }
                    }
                }
                val searchConnections = _toolBindingState.value.connections.filter {
                    it.type in WEB_SEARCH_TYPES && (dev.chungjungsoo.gptmobile.data.model.ToolServiceCatalog.forConnection(it).id == serviceId || dev.chungjungsoo.gptmobile.data.model.ToolPluginId.connection(it.connectionUid) == serviceId)
                }
                if (enabled && latest.isToolPluginEnabled(serviceId) && searchConnections.isNotEmpty()) {
                    val selected = _toolBindingState.value.selectedSearchConnectionUids + searchConnections.map { it.connectionUid }
                    toolConnectionRepository.replaceWebSearchBindings(platformUid, selected)
                    _toolBindingState.update { it.copy(selectedSearchConnectionUids = selected) }
                }
                // Read fresh after discovery so asynchronous settings changes are retained.
                settingRepository.mutateFeatureSettings { current -> current.withProfileToolPluginEnabled(platformUid, serviceId, enabled) }
                paired?.requestSync()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showToolError(error)
            } finally {
                behaviorMutex.unlock()
            }
        }
    }

    val debugMode = settingRepository.observeDebugMode().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val platformState: StateFlow<PlatformV2?> = settingRepository.observePlatformV2ByUid(platformUid)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val providerConnectionState: StateFlow<ProviderConnection?> = combine(
        platformState,
        settingRepository.observeProviderConnections()
    ) { platform, connections ->
        platform?.providerConnectionUid?.let { uid ->
            connections.firstOrNull { it.uid == uid }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val reusableLabels: StateFlow<List<ProfileLabel>> =
        settingRepository.observePlatformV2s()
            .map { profiles -> collectReusableProfileLabels(profiles.map { it.labels }) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _catalogEntries = MutableStateFlow<List<CatalogEntry>>(emptyList())
    val catalogEntries = _catalogEntries.asStateFlow()

    val downloadedLocalModels: StateFlow<List<DownloadedLocalModelOption>> = combine(
        localModelRepository.observeAll(),
        _catalogEntries
    ) { models, catalog ->
        val names = catalog.associate { it.id to it.displayName }
        models.filter { it.status == LocalModelStatus.READY }.map { model ->
            DownloadedLocalModelOption(
                catalogEntryId = model.catalogEntryId,
                displayName = names[model.catalogEntryId]?.takeIf { it.isNotBlank() } ?: model.catalogEntryId,
                compatibilityIssue = dev.chungjungsoo.gptmobile.data.localmodel.LocalModelCompatibility.unsupportedReason("", model.fileName)
            )
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val acceleratorOptions: StateFlow<List<AcceleratorOption>> = combine(platformState, _catalogEntries, localModelRepository.observeAll()) { platform, catalog, records ->
        val entry = catalog.firstOrNull { it.id == platform?.model }?.let { entry ->
            records.firstOrNull { it.catalogEntryId == entry.id }?.let { dev.chungjungsoo.gptmobile.data.localmodel.LocalModelPackages.forInstalledFile(entry, it.fileName) } ?: entry
        }
        if (entry != null) {
            LocalAccelerators.choices(entry, deviceSocModel)
        } else {
            LocalAccelerators.choices(
                supported = entry?.supportedAccelerators ?: listOf(LocalAccelerators.CPU, LocalAccelerators.GPU),
                socToModelFiles = entry?.socToModelFiles.orEmpty(),
                deviceSocModel = deviceSocModel
            )
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _dialogState = MutableStateFlow(DialogState())
    val dialogState: StateFlow<DialogState> = _dialogState.asStateFlow()

    private val _isDeleted = MutableStateFlow(false)
    val isDeleted: StateFlow<Boolean> = _isDeleted.asStateFlow()

    private val _userMessage = MutableStateFlow<Int?>(null)
    val userMessage: StateFlow<Int?> = _userMessage.asStateFlow()

    private val _toolBindingState = MutableStateFlow(ToolBindingState())
    val toolBindingState: StateFlow<ToolBindingState> = _toolBindingState.asStateFlow()
    private var bindingLoadJob: Job? = null
    private var mcpDiscoveryJob: Job? = null

    private val _openRouterCreditsState = MutableStateFlow<OpenRouterCreditsUiState>(OpenRouterCreditsUiState.Idle)
    val openRouterCreditsState: StateFlow<OpenRouterCreditsUiState> = _openRouterCreditsState.asStateFlow()

    private val _ollamaServerState = MutableStateFlow<OllamaServerUiState>(OllamaServerUiState.Idle)
    val ollamaServerState: StateFlow<OllamaServerUiState> = _ollamaServerState.asStateFlow()

    init {
        loadToolBindings()
        loadCatalog()
        observeOllamaServer()
    }

    private fun loadCatalog() {
        viewModelScope.launch {
            _catalogEntries.value = modelCatalogRepository.getVisibleEntries()
        }
    }

    private fun observeOllamaServer() {
        viewModelScope.launch {
            platformState.collect { platform ->
                if (platform?.compatibleType == ClientType.OLLAMA && !platform.apiUrl.isNullOrBlank()) {
                    if (_ollamaServerState.value is OllamaServerUiState.Idle) {
                        checkOllamaServer()
                    }
                } else if (platform?.compatibleType != ClientType.OLLAMA) {
                    _ollamaServerState.value = OllamaServerUiState.Idle
                }
            }
        }
    }

    fun checkOllamaServer() {
        val platform = platformState.value ?: return
        if (platform.compatibleType != ClientType.OLLAMA) return
        val url = platform.apiUrl?.trim().orEmpty()
        if (url.isBlank()) {
            _ollamaServerState.value = OllamaServerUiState.Idle
            return
        }

        viewModelScope.launch {
            _ollamaServerState.value = OllamaServerUiState.Checking
            val healthResult = ollamaServerRepository.checkHealth(url)
            healthResult.onSuccess { health ->
                val modelsResult = ollamaServerRepository.fetchModels(url)
                val models = modelsResult.getOrDefault(emptyList())
                _ollamaServerState.value = OllamaServerUiState.Connected(
                    version = health.version,
                    latencyMs = health.latencyMs,
                    models = models
                )
            }.onFailure { error ->
                _ollamaServerState.value = OllamaServerUiState.Error(
                    message = error.message ?: "Failed to connect to Ollama server"
                )
            }
        }
    }

    fun refreshOpenRouterCredits(forceRefresh: Boolean = false) {
        // Account data is owned by the explicit connection workspace; regular keys never probe /credits.
        _openRouterCreditsState.value = OpenRouterCreditsUiState.Idle
    }

    fun loadToolBindings() {
        if (_toolBindingState.value.isMcpToolsDialogOpen) return
        bindingLoadJob?.cancel()
        bindingLoadJob = viewModelScope.launch {
            runSuspendCatching {
                nativeMarketplaceRegistry?.load()
                readToolBindings()
            }.onSuccess { state ->
                currentCoroutineContext().ensureActive()
                _toolBindingState.value = state
            }.onFailure(::showToolError)
        }
    }

    private suspend fun readToolBindings(): ToolBindingState {
        val connections = toolConnectionRepository.listConnections()
        val bindings = toolConnectionRepository.listBindingsByProfile(platformUid)
        val mcpConnections = connections.filter { it.type == ToolConnectionType.MCP }
        val mcpConnectionUids = mcpConnections.map { it.connectionUid }.toSet()
        val searchConnections = connections.filter { it.type in WEB_SEARCH_TYPES }
        val searchConnectionUids = searchConnections.map { it.connectionUid }.toSet()
        return ToolBindingState(
            connections = connections,
            searchConnections = searchConnections,
            selectedSearchConnectionUids = bindings.filter {
                it.toolName == WEB_SEARCH_TOOL && it.connectionUid in searchConnectionUids
            }.mapNotNull { it.connectionUid }.toSet(),
            readUrlEnabled = bindings.any { it.toolName == BuiltInAgentTool.READ_URL && it.connectionUid == null },
            deviceLocationEnabled = bindings.any {
                it.toolName == BuiltInAgentTool.DEVICE_LOCATION && it.connectionUid == null
            },
            mcpConnections = mcpConnections,
            selectedMcpTools = bindings.mapNotNull { binding ->
                binding.connectionUid?.takeIf { it in mcpConnectionUids }?.let { ToolBindingSelection(it, binding.toolName) }
            }.toSet(),
            errorMessage = null
        )
    }

    fun toggleEnabled() {
        val platform = platformState.value ?: return
        val enabling = !platform.enabled
        if (enabling && platform.compatibleType == ClientType.LITERT_LM) {
            viewModelScope.launch {
                val model = localModelRepository.getById(platform.model)
                if (model?.status != LocalModelStatus.READY) {
                    _userMessage.value = R.string.local_platform_model_not_downloaded
                    return@launch
                }
                updatePlatform(platform.copy(enabled = true))
            }
            return
        }
        updatePlatform(platform.copy(enabled = enabling))
    }

    fun clearUserMessage() {
        _userMessage.value = null
    }

    fun consumeUserMessage() {
        _userMessage.value = null
    }

    fun clearToolError() {
        _toolBindingState.update { it.copy(errorMessage = null) }
    }

    fun toggleStream() {
        val platform = platformState.value ?: return
        updatePlatform(platform.copy(stream = !platform.stream))
    }

    fun toggleReasoning() {
        val platform = platformState.value ?: return
        val preference = dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPolicy.capture(platform.reasoning, featureSettings.value.profileReasoningPreferences[platform.uid])
        setProfileReasoningMode(if (preference.mode == dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF) dev.chungjungsoo.gptmobile.data.context.ReasoningMode.AUTO else dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF)
    }

    fun setProfileReasoningMode(mode: dev.chungjungsoo.gptmobile.data.context.ReasoningMode) {
        val profile = platformState.value ?: return
        viewModelScope.launch {
            val permitted = mode != dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF
            if (profile.reasoning != permitted) settingRepository.updatePlatformV2(profile.copy(reasoning = permitted))
            settingRepository.mutateFeatureSettings { current ->
                val preference = current.profileReasoningPreferences[profile.uid] ?: dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPreference()
                current.copy(
                    profileReasoningPreferences = current.profileReasoningPreferences +
                        (profile.uid to preference.copy(mode = mode, origin = dev.chungjungsoo.gptmobile.data.context.ReasoningPreferenceOrigin.USER)),
                    llamaReasoningModes = if (profile.compatibleType == ClientType.LLAMA) current.llamaReasoningModes + (profile.uid to mode) else current.llamaReasoningModes
                )
            }
        }
    }

    fun setLlamaReasoningOptions(options: LlamaReasoningOptions?) {
        val profile = platformState.value?.takeIf { it.compatibleType == ClientType.LLAMA && it.enabled } ?: return
        if (options?.isValid() == false) return
        viewModelScope.launch {
            settingRepository.mutateFeatureSettings { current ->
                // Read inside the mutation so an intervening mode change cannot be undone.
                val previous = ProfileReasoningPolicy.capture(
                    profile.reasoning,
                    current.profileReasoningPreferences[profile.uid],
                    current.llamaReasoningModes[profile.uid]
                )
                current.copy(profileReasoningPreferences = current.profileReasoningPreferences + (profile.uid to previous.copy(llama = options)))
            }
        }
    }

    fun cycleEngineeringMode() {
        val platform = platformState.value ?: return
        viewModelScope.launch {
            settingRepository.mutateFeatureSettings { current ->
                val previous = current.engineeringProfiles[platform.uid] ?: dev.chungjungsoo.gptmobile.data.context.EngineeringProfileSettings()
                val modes = dev.chungjungsoo.gptmobile.data.context.EngineeringMode.entries
                current.copy(engineeringProfiles = current.engineeringProfiles + (platform.uid to previous.copy(mode = modes[(previous.mode.ordinal + 1) % modes.size])))
            }
        }
    }

    private val _reasoningCapability = MutableStateFlow(ReasoningCapabilityUiState())
    val reasoningCapability = _reasoningCapability.asStateFlow()
    private var reasoningCheckJob: Job? = null
    private var reasoningCheckGeneration = 0L

    fun checkReasoningCapability(forceRefresh: Boolean = false) {
        val generation = ++reasoningCheckGeneration
        reasoningCheckJob?.cancel()
        val profile = platformState.value
        if (profile == null || profile.compatibleType != ClientType.LLAMA || !profile.enabled) {
            _reasoningCapability.value = ReasoningCapabilityUiState()
            return
        }
        val mode = dev.chungjungsoo.gptmobile.data.context.ReasoningPolicy.preference(profile.reasoning, featureSettings.value.llamaReasoningModes[profile.uid])
        _reasoningCapability.value = ReasoningCapabilityUiState(checking = true)
        reasoningCheckJob = viewModelScope.launch {
            try {
                val observation = reasoningCapabilities?.check(profile, mode, forceRefresh)
                if (generation == reasoningCheckGeneration && platformState.value == profile && mode == dev.chungjungsoo.gptmobile.data.context.ReasoningPolicy.preference(profile.reasoning, featureSettings.value.llamaReasoningModes[profile.uid])) {
                    _reasoningCapability.value = ReasoningCapabilityUiState(observation = observation)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (generation == reasoningCheckGeneration) _reasoningCapability.value = ReasoningCapabilityUiState()
            }
        }
    }

    fun switchLlamaReasoningToAuto() {
        if (platformState.value?.compatibleType == ClientType.LLAMA) setProfileReasoningMode(dev.chungjungsoo.gptmobile.data.context.ReasoningMode.AUTO)
    }

    fun cycleLlamaReasoning() {
        val platform = platformState.value ?: return
        val modes = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.entries
        val previous = dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPolicy.capture(platform.reasoning, featureSettings.value.profileReasoningPreferences[platform.uid], featureSettings.value.llamaReasoningModes[platform.uid]).mode
        setProfileReasoningMode(modes[(previous.ordinal + 1) % modes.size])
    }

    fun toggleDisableAllTools() {
        val platform = platformState.value ?: return
        updatePlatform(platform.copy(disableAllTools = !platform.disableAllTools))
    }

    fun toggleDisableRemoteTools() {
        val platform = platformState.value ?: return
        updatePlatform(platform.copy(disableRemoteTools = !platform.disableRemoteTools))
    }

    fun toggleDisableLocalTools() {
        val platform = platformState.value ?: return
        updatePlatform(platform.copy(disableLocalTools = !platform.disableLocalTools))
    }

    fun recommendedMaxTokens(): Int = resolvedEngineMaxTokens(
        requestedMaxTokens = DEFAULT_MAX_TOKENS_CAP,
        accelerator = platformState.value?.accelerator.orEmpty(),
        entry = _catalogEntries.value.firstOrNull { it.id == platformState.value?.model },
        deviceSocModel = deviceSocModel,
        deviceRamGb = deviceRamGb
    )

    private val _pendingProviderActivation = MutableStateFlow<PlatformV2?>(null)
    val pendingProviderActivation = _pendingProviderActivation.asStateFlow()

    fun dismissProviderActivation() {
        _pendingProviderActivation.value = null
    }

    fun confirmProviderActivation() {
        val profile = _pendingProviderActivation.value ?: return
        viewModelScope.launch {
            settingRepository.acceptProviderActivation(profile)
            persistPlatform(profile)
            _pendingProviderActivation.value = null
        }
    }

    fun updatePlatform(platform: PlatformV2) {
        viewModelScope.launch {
            if (platform.enabled && settingRepository.providerActivationRequired(platform)) {
                _pendingProviderActivation.value = platform
            } else {
                persistPlatform(platform)
            }
        }
    }

    private suspend fun persistPlatform(platform: PlatformV2) {
        val previous = platformState.value
        settingRepository.updatePlatformV2(platform)
        if (previous != null &&
            (previous.enabled != platform.enabled || previous.disableAllTools != platform.disableAllTools || previous.disableRemoteTools != platform.disableRemoteTools)
        ) {
            paired?.requestSync()
        }
    }

    fun selectFreeProvider(provider: FreeAiProvider) {
        val platform = platformState.value ?: return
        if (platform.compatibleType != ClientType.FREE) return
        if (!provider.isAvailable) {
            _userMessage.value = R.string.free_ai_approval_description
            return
        }
        viewModelScope.launch {
            try {
                val connection = settingRepository.fetchProviderConnections().firstOrNull {
                    it.uid == dev.chungjungsoo.gptmobile.data.free.FreeModelCatalog.CONNECTION_UID
                } ?: settingRepository.addProviderConnection(
                    ProviderConnection(name = provider.displayName, compatibleType = ClientType.FREE, apiUrl = provider.apiUrl),
                    credential = null
                )
                settingRepository.updatePlatformV2(provider.applyTo(platform.copy(model = provider.model)).copy(providerConnectionUid = connection.uid))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _userMessage.value = R.string.free_ai_switch_failed
            }
        }
    }

    fun resetFreeToolPermissions() {
        runCatching { requireNotNull(freeToolConsent).revokeProfile(platformUid) }
            .onSuccess { _userMessage.value = R.string.free_tool_permissions_reset }
            .onFailure { _userMessage.value = R.string.free_tool_permissions_reset_failed }
    }

    fun updatePlatformName(name: String) {
        val platform = platformState.value ?: return
        updatePlatform(platform.copy(name = name))
        closePlatformNameDialog()
    }

    fun updateApiUrl(url: String) {
        val platform = platformState.value ?: return
        val connection = providerConnectionState.value
        if (connection != null) {
            viewModelScope.launch {
                settingRepository.updateProviderConnection(
                    connection.copy(apiUrl = url.trim()),
                    credential = null
                )
                closeApiUrlDialog()
                if (platform.compatibleType == ClientType.OLLAMA) {
                    checkOllamaServer()
                }
            }
        } else {
            updatePlatform(platform.copy(apiUrl = url))
            closeApiUrlDialog()
            if (platform.compatibleType == ClientType.OLLAMA) {
                checkOllamaServer()
            }
        }
    }

    fun updateApiToken(token: String) {
        val platform = platformState.value ?: return
        if (platform.compatibleType == ClientType.FREE) {
            if (FreeAiProvider.requireFor(platform).acceptsUserToken) updatePlatform(platform.copy(token = token))
            closeApiTokenDialog()
            return
        }
        val connection = providerConnectionState.value
        if (connection != null) {
            viewModelScope.launch {
                settingRepository.updateProviderConnection(connection, credential = token)
                closeApiTokenDialog()
            }
        } else {
            updatePlatform(platform.copy(token = token))
            closeApiTokenDialog()
        }
    }

    fun updateApiModel(model: String) {
        val platform = platformState.value ?: return
        if (platform.compatibleType == ClientType.LITERT_LM) {
            val entry = _catalogEntries.value.firstOrNull { it.id == model }
            if (entry != null) {
                val defaults = localSamplingDefaults(
                    entry = entry,
                    deviceSocModel = deviceSocModel,
                    deviceRamGb = deviceRamGb
                )
                updatePlatform(
                    platform.copy(
                        model = model,
                        accelerator = defaults.accelerator,
                        temperature = defaults.temperature,
                        topP = defaults.topP,
                        topK = defaults.topK,
                        maxTokens = platform.maxTokens
                    )
                )
            } else {
                // Imported packages have no verified NPU variant/capability metadata.
                updatePlatform(platform.copy(model = model, accelerator = LocalAccelerators.GPU))
            }
        } else {
            updatePlatform(platform.copy(model = model))
        }
        closeApiModelDialog()
    }

    fun updateTemperature(temperature: Float?) {
        val platform = platformState.value ?: return
        updatePlatform(platform.copy(temperature = temperature))
        closeTemperatureDialog()
    }

    fun updateTopP(topP: Float?) {
        val platform = platformState.value ?: return
        updatePlatform(platform.copy(topP = topP))
        closeTopPDialog()
    }

    fun updateCreativity(value: Float) {
        val platform = platformState.value ?: return
        val sampling = SamplingCreativity.toSampling(value)
        updatePlatform(
            platform.copy(
                temperature = sampling.temperature,
                topP = sampling.topP
            )
        )
    }

    fun saveProfileLabels(labels: List<ProfileLabel>) {
        val current = platformState.value ?: return
        viewModelScope.launch {
            val desiredColors = labels.associateBy(ProfileLabel::key)
            val profiles = settingRepository.fetchPlatformV2s()
            profiles.forEach { profile ->
                val linked = parseProfileLabels(profile.labels)
                val recolored = linked.map { existing ->
                    desiredColors[existing.key]
                        ?.colorHex
                        ?.let { existing.copy(colorHex = it) }
                        ?: existing
                }
                val targetLabels = if (profile.uid == current.uid) labels else recolored
                val encoded = encodeProfileLabels(targetLabels)
                if (encoded != profile.labels) {
                    settingRepository.updatePlatformV2(profile.copy(labels = encoded))
                }
            }
            closeLabelsDialog()
        }
    }

    fun updateTopK(topK: Int?) {
        val platform = platformState.value ?: return
        updatePlatform(platform.copy(topK = topK))
        closeTopKDialog()
    }

    fun updateLocalContext(tokens: Int?) {
        val value = dev.chungjungsoo.gptmobile.data.localruntime.LocalContextPreference(if (tokens == null) "AUTO" else "MANUAL", tokens).validated()
        viewModelScope.launch {
            settingRepository.mutateFeatureSettings { current -> current.copy(localContextPreferences = current.localContextPreferences + (platformUid to value)) }
        }
    }

    fun updateMaxTokens(maxTokens: Int?) {
        val platform = platformState.value ?: return
        if (maxTokens != null && maxTokens < MIN_MAX_TOKENS) return
        updatePlatform(platform.copy(maxTokens = maxTokens))
        closeMaxTokensDialog()
    }

    fun updateAccelerator(accelerator: String?) {
        val platform = platformState.value ?: return
        val allowed = acceleratorOptions.value.filter { it.enabled }.map { it.accelerator }.toSet()
        val normalized = accelerator?.let { LocalAccelerators.normalize(it) }?.takeIf { it in allowed } ?: return
        updatePlatform(platform.copy(accelerator = normalized))
        closeAcceleratorDialog()
    }

    fun updateSystemPrompt(prompt: String?) {
        val platform = platformState.value ?: return
        updatePlatform(platform.copy(systemPrompt = prompt?.takeIf { it.isNotBlank() }))
        closeSystemPromptDialog()
    }

    fun updateTimeout(timeout: Int) {
        val platform = platformState.value ?: return
        updatePlatform(platform.copy(timeout = timeout))
        closeTimeoutDialog()
    }

    fun updateGeminiSafetySettings(
        harassment: String,
        hateSpeech: String,
        sexuallyExplicit: String,
        dangerousContent: String
    ) {
        val platform = platformState.value ?: return
        updatePlatform(
            platform.copy(
                harassmentSafetyThreshold = harassment,
                hateSpeechSafetyThreshold = hateSpeech,
                sexuallyExplicitSafetyThreshold = sexuallyExplicit,
                dangerousContentSafetyThreshold = dangerousContent
            )
        )
        closeGeminiSafetyDialog()
    }

    fun updateOpenRouterRouting(routingJson: String?) {
        val platform = platformState.value ?: return
        updatePlatform(platform.copy(openRouterRouting = routingJson))
        closeOpenRouterSettingsDialog()
    }

    fun updateOllamaOptions(optionsJson: String?) {
        val platform = platformState.value ?: return
        updatePlatform(platform.copy(ollamaOptions = optionsJson))
        closeOllamaAdvancedDialog()
    }

    fun deletePlatform() {
        val platform = platformState.value ?: return
        viewModelScope.launch {
            settingRepository.deletePlatformV2(platform)
            _isDeleted.value = true
            closeDeleteDialog()
        }
    }

    // Dialog state management
    fun openPlatformNameDialog() {
        _dialogState.update { it.copy(isPlatformNameDialogOpen = true) }
    }

    fun closePlatformNameDialog() {
        _dialogState.update { it.copy(isPlatformNameDialogOpen = false) }
    }

    fun openLabelsDialog() {
        _dialogState.update { it.copy(isLabelsDialogOpen = true) }
    }

    fun closeLabelsDialog() {
        _dialogState.update { it.copy(isLabelsDialogOpen = false) }
    }

    fun openApiUrlDialog() {
        _dialogState.update { it.copy(isApiUrlDialogOpen = true) }
    }

    fun closeApiUrlDialog() {
        _dialogState.update { it.copy(isApiUrlDialogOpen = false) }
    }

    fun openApiTokenDialog() {
        _dialogState.update { it.copy(isApiTokenDialogOpen = true) }
    }

    fun closeApiTokenDialog() {
        _dialogState.update { it.copy(isApiTokenDialogOpen = false) }
    }

    fun openApiModelDialog() {
        _dialogState.update { it.copy(isApiModelDialogOpen = true) }
    }

    fun closeApiModelDialog() {
        _dialogState.update { it.copy(isApiModelDialogOpen = false) }
    }

    fun openTemperatureDialog() {
        _dialogState.update { it.copy(isTemperatureDialogOpen = true) }
    }

    fun closeTemperatureDialog() {
        _dialogState.update { it.copy(isTemperatureDialogOpen = false) }
    }

    fun openTopPDialog() {
        _dialogState.update { it.copy(isTopPDialogOpen = true) }
    }

    fun closeTopPDialog() {
        _dialogState.update { it.copy(isTopPDialogOpen = false) }
    }

    fun openTopKDialog() {
        _dialogState.update { it.copy(isTopKDialogOpen = true) }
    }

    fun closeTopKDialog() {
        _dialogState.update { it.copy(isTopKDialogOpen = false) }
    }

    fun openMaxTokensDialog() {
        _dialogState.update { it.copy(isMaxTokensDialogOpen = true) }
    }

    fun closeMaxTokensDialog() {
        _dialogState.update { it.copy(isMaxTokensDialogOpen = false) }
    }

    fun openAcceleratorDialog() {
        _dialogState.update { it.copy(isAcceleratorDialogOpen = true) }
    }

    fun closeAcceleratorDialog() {
        _dialogState.update { it.copy(isAcceleratorDialogOpen = false) }
    }

    fun openSystemPromptDialog() {
        _dialogState.update { it.copy(isSystemPromptDialogOpen = true) }
    }

    fun closeSystemPromptDialog() {
        _dialogState.update { it.copy(isSystemPromptDialogOpen = false) }
    }

    fun openTimeoutDialog() {
        _dialogState.update { it.copy(isTimeoutDialogOpen = true) }
    }

    fun closeTimeoutDialog() {
        _dialogState.update { it.copy(isTimeoutDialogOpen = false) }
    }

    fun openGeminiSafetyDialog() {
        _dialogState.update { it.copy(isGeminiSafetyDialogOpen = true) }
    }

    fun closeGeminiSafetyDialog() {
        _dialogState.update { it.copy(isGeminiSafetyDialogOpen = false) }
    }

    fun openOpenRouterSettingsDialog() {
        _dialogState.update { it.copy(isOpenRouterSettingsDialogOpen = true) }
    }

    fun closeOpenRouterSettingsDialog() {
        _dialogState.update { it.copy(isOpenRouterSettingsDialogOpen = false) }
    }

    fun openOllamaAdvancedDialog() {
        _dialogState.update { it.copy(isOllamaAdvancedDialogOpen = true) }
    }

    fun closeOllamaAdvancedDialog() {
        _dialogState.update { it.copy(isOllamaAdvancedDialogOpen = false) }
    }

    fun openLlamaAdvancedDialog() {
        _dialogState.update { it.copy(isLlamaAdvancedDialogOpen = true) }
    }

    fun closeLlamaAdvancedDialog() {
        _dialogState.update { it.copy(isLlamaAdvancedDialogOpen = false) }
    }

    fun openDeleteDialog() {
        _dialogState.update { it.copy(isDeleteDialogOpen = true) }
    }

    fun closeDeleteDialog() {
        _dialogState.update { it.copy(isDeleteDialogOpen = false) }
    }

    private suspend fun discoverOptions(connections: List<ToolConnection>, refresh: Boolean): List<McpToolOption> {
        val features = settingRepository.getFeatureSettings()
        if (!features.remoteMcpConnections) return emptyList()
        return coroutineScope {
            connections.filter { connection ->
                features.isToolPluginEnabled(ToolServiceCatalog.forConnection(connection).id) &&
                    features.isToolPluginEnabled(ToolPluginId.connection(connection.connectionUid))
            }.map { connection ->
                async {
                    runSuspendCatching {
                        agentToolResolver.discoverMcpTools(connection, forceRefresh = refresh, awaitCompletion = true).map { tool ->
                            McpToolOption(
                                connectionUid = connection.connectionUid,
                                connectionName = connection.name,
                                toolName = tool.name,
                                modelToolName = namespaceMcpToolName(connection.alias, tool.name),
                                description = tool.description
                            )
                        }
                    }.getOrDefault(emptyList())
                }
            }.awaitAll().flatten().sortedWith(compareBy({ it.connectionName }, { it.toolName }))
        }
    }

    fun openSearchBackendDialog() {
        _toolBindingState.update { it.copy(isSearchBackendDialogOpen = true, errorMessage = null) }
        viewModelScope.launch {
            runSuspendCatching {
                discoverOptions(_toolBindingState.value.mcpConnections, refresh = false)
            }.onSuccess { options ->
                _toolBindingState.update { if (it.isSearchBackendDialogOpen) it.copy(mcpToolOptions = options) else it }
            }.onFailure(::showToolError)
        }
    }

    fun closeSearchBackendDialog() {
        _toolBindingState.update { it.copy(isSearchBackendDialogOpen = false) }
    }

    fun selectSearchBackends(
        connectionUids: Set<String>,
        selectedTools: Set<ToolBindingSelection> = _toolBindingState.value.selectedMcpTools,
        builtInChange: Boolean? = null
    ) {
        viewModelScope.launch {
            runSuspendCatching {
                behaviorMutex.withLock {
                    val mcpChanged = selectedTools != _toolBindingState.value.selectedMcpTools
                    if (builtInChange == true) {
                        check(settingRepository.getFeatureSettings().savedToolPluginState(ToolPluginId.WEB_ACCESS)) { "Resume web access in Plugins & Tools first." }
                        check(platformState.value?.let { !it.disableAllTools && !it.disableRemoteTools } == true) { "Enable online tools for this profile first." }
                    }
                    toolConnectionRepository.replaceWebSearchBindings(platformUid, connectionUids)
                    toolConnectionRepository.replaceMcpToolBindings(platformUid, selectedTools.toList())
                    if (builtInChange != null) {
                        settingRepository.mutateFeatureSettings { current ->
                            check(!builtInChange || current.savedToolPluginState(ToolPluginId.WEB_ACCESS)) { "Web access was paused. Review your choices." }
                            current.withProfileToolPluginEnabled(platformUid, ToolPluginId.WEB_SEARCH, builtInChange)
                        }
                    }
                    if (mcpChanged || builtInChange != null) paired?.requestSync()
                    _toolBindingState.update {
                        it.copy(selectedSearchConnectionUids = connectionUids, selectedMcpTools = selectedTools, isSearchBackendDialogOpen = false, errorMessage = null)
                    }
                }
                refreshSearchInventory()
            }.onFailure(::showToolError)
        }
    }

    fun toggleReadUrl(enabled: Boolean) {
        viewModelScope.launch {
            runSuspendCatching {
                toolConnectionRepository.setReadUrlBinding(platformUid, enabled)
                _toolBindingState.update { it.copy(readUrlEnabled = enabled, errorMessage = null) }
            }.onFailure(::showToolError)
        }
    }

    fun toggleDeviceLocation(enabled: Boolean) {
        viewModelScope.launch {
            runSuspendCatching {
                toolConnectionRepository.setBuiltInToolBinding(
                    platformUid,
                    BuiltInAgentTool.DEVICE_LOCATION,
                    enabled
                )
                _toolBindingState.update {
                    it.copy(deviceLocationEnabled = enabled, errorMessage = null)
                }
            }.onFailure(::showToolError)
        }
    }

    fun openMcpToolsDialog() {
        // Rotation must not reset an in-progress selection or start a second discovery.
        if (_toolBindingState.value.isMcpToolsDialogOpen) return
        bindingLoadJob?.cancel()
        mcpDiscoveryJob?.cancel()
        _toolBindingState.update { it.copy(isMcpToolsDialogOpen = true, isMcpToolsLoading = true, errorMessage = null) }
        mcpDiscoveryJob = viewModelScope.launch {
            try {
                // The marketplace can navigate here immediately after a save, before the initial
                // profile load finishes. Always discover and edit the same persisted snapshot.
                val saved = readToolBindings()
                val options = discoverOptions(saved.mcpConnections, refresh = true)
                currentCoroutineContext().ensureActive()
                _toolBindingState.value = saved.copy(
                    isMcpToolsDialogOpen = true,
                    pendingMcpTools = saved.selectedMcpTools,
                    mcpToolOptions = options
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _toolBindingState.update {
                    it.copy(
                        isMcpToolsDialogOpen = false,
                        isMcpToolsLoading = false,
                        errorMessage = "Could not load saved tool selections. Reopen this page to retry."
                    )
                }
            }
        }
    }

    fun closeMcpToolsDialog() {
        mcpDiscoveryJob?.cancel()
        _toolBindingState.update {
            it.copy(
                isMcpToolsDialogOpen = false,
                isMcpToolsLoading = false,
                pendingMcpTools = emptySet()
            )
        }
    }

    fun toggleMcpTool(connectionUid: String, toolName: String) {
        _toolBindingState.update { state ->
            val updated = state.pendingMcpTools.toMutableSet()
            val item = ToolBindingSelection(connectionUid, toolName)
            if (item in updated) {
                updated.remove(item)
            } else {
                updated.add(item)
            }
            state.copy(pendingMcpTools = updated)
        }
    }

    fun togglePendingMcpTool(connectionUid: String, toolName: String, enabled: Boolean) {
        _toolBindingState.update { state ->
            val updated = state.pendingMcpTools.toMutableSet()
            val item = ToolBindingSelection(connectionUid, toolName)
            if (enabled) {
                updated.add(item)
            } else {
                updated.remove(item)
            }
            state.copy(pendingMcpTools = updated)
        }
    }

    fun saveMcpTools() = saveMcpToolSelections()

    fun saveMcpTools(onSaved: () -> Unit) {
        saveMcpToolSelections(onSaved)
    }

    fun saveMcpToolSelections(onSaved: () -> Unit = {}) {
        val state = _toolBindingState.value
        if (!state.isMcpToolsDialogOpen || state.isMcpToolsLoading) return
        val selections = state.pendingMcpTools
        val additions = selections - state.selectedMcpTools
        viewModelScope.launch {
            runSuspendCatching {
                if (selections == state.selectedMcpTools) return@runSuspendCatching
                toolConnectionRepository.replaceMcpToolBindings(platformUid, selections.toList())
                // Unchanged or unavailable rows can be paused independently. Leave their grants alone.
                if (additions.isEmpty()) return@runSuspendCatching
                behaviorMutex.lock()
                try {
                    val connections = toolConnectionRepository.listConnections().associateBy { it.connectionUid }
                    val identities = additions.flatMap { selection ->
                        listOfNotNull(
                            connections[selection.connectionUid]?.let { dev.chungjungsoo.gptmobile.data.model.ToolServiceCatalog.forConnection(it).id },
                            dev.chungjungsoo.gptmobile.data.model.ToolPluginId.connection(selection.connectionUid)
                        )
                    }.toSet()
                    settingRepository.mutateFeatureSettings { latest -> identities.fold(latest) { settings, id -> settings.withProfileToolPluginEnabled(platformUid, id, true) } }
                } finally {
                    behaviorMutex.unlock()
                }
            }
                .onSuccess {
                    // A PC offer may have arrived before this profile had a saved binding.
                    if (selections != state.selectedMcpTools) paired?.requestSync()
                    _toolBindingState.update {
                        it.copy(
                            selectedMcpTools = selections,
                            pendingMcpTools = emptySet(),
                            isMcpToolsDialogOpen = false,
                            errorMessage = null
                        )
                    }
                    onSaved()
                }
                .onFailure(::showToolError)
        }
    }

    private fun showToolError(error: Throwable) {
        _toolBindingState.update { it.copy(errorMessage = error.message ?: "Tool binding update failed.") }
    }

    data class DialogState(
        val isPlatformNameDialogOpen: Boolean = false,
        val isLabelsDialogOpen: Boolean = false,
        val isApiUrlDialogOpen: Boolean = false,
        val isApiTokenDialogOpen: Boolean = false,
        val isApiModelDialogOpen: Boolean = false,
        val isTemperatureDialogOpen: Boolean = false,
        val isTopPDialogOpen: Boolean = false,
        val isTopKDialogOpen: Boolean = false,
        val isMaxTokensDialogOpen: Boolean = false,
        val isAcceleratorDialogOpen: Boolean = false,
        val isSystemPromptDialogOpen: Boolean = false,
        val isTimeoutDialogOpen: Boolean = false,
        val isGeminiSafetyDialogOpen: Boolean = false,
        val isOpenRouterSettingsDialogOpen: Boolean = false,
        val isOllamaAdvancedDialogOpen: Boolean = false,
        val isLlamaAdvancedDialogOpen: Boolean = false,
        val isDeleteDialogOpen: Boolean = false
    )

    data class ToolBindingState(
        val connections: List<ToolConnection> = emptyList(),
        val searchConnections: List<ToolConnection> = emptyList(),
        val selectedSearchConnectionUids: Set<String> = emptySet(),
        val readUrlEnabled: Boolean = false,
        val deviceLocationEnabled: Boolean = false,
        val mcpConnections: List<ToolConnection> = emptyList(),
        val selectedMcpTools: Set<ToolBindingSelection> = emptySet(),
        val pendingMcpTools: Set<ToolBindingSelection> = emptySet(),
        val mcpToolOptions: List<McpToolOption> = emptyList(),
        val isSearchBackendDialogOpen: Boolean = false,
        val isMcpToolsDialogOpen: Boolean = false,
        val isMcpToolsLoading: Boolean = false,
        val errorMessage: String? = null
    )

    data class McpToolOption(
        val connectionUid: String,
        val connectionName: String,
        val toolName: String,
        val modelToolName: String,
        val description: String?
    )

    companion object {
        private const val WEB_SEARCH_TOOL = "web_search"
        private val WEB_SEARCH_TYPES = ToolConnectionType.WEB_SEARCH_TYPES
        const val MIN_TOP_K = 1
        const val MAX_TOP_K = 128
        const val MIN_MAX_TOKENS = 1
        const val DEFAULT_MAX_TOKENS_CAP = 32768
    }
}
