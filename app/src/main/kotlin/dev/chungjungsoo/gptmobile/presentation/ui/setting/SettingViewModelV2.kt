package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chungjungsoo.gptmobile.data.backup.BackupFailure
import dev.chungjungsoo.gptmobile.data.backup.BackupProtection
import dev.chungjungsoo.gptmobile.data.backup.BackupRestorePreview
import dev.chungjungsoo.gptmobile.data.backup.BackupRestoreResult
import dev.chungjungsoo.gptmobile.data.backup.BackupStatus
import dev.chungjungsoo.gptmobile.data.backup.CompleteBackupManager
import dev.chungjungsoo.gptmobile.data.backup.CompleteBackupSection
import dev.chungjungsoo.gptmobile.data.backup.CompleteBackupSelection
import dev.chungjungsoo.gptmobile.data.backup.RestorePhase
import dev.chungjungsoo.gptmobile.data.backup.RestoreProgress
import dev.chungjungsoo.gptmobile.data.backup.RestoreRequirement
import dev.chungjungsoo.gptmobile.data.backup.backupFailureKind
import dev.chungjungsoo.gptmobile.data.backup.backupFailureMessage
import dev.chungjungsoo.gptmobile.data.backup.backupFailureText
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ProviderConnection
import dev.chungjungsoo.gptmobile.data.diagnostics.BackupAction
import dev.chungjungsoo.gptmobile.data.diagnostics.BackupSignal
import dev.chungjungsoo.gptmobile.data.diagnostics.BackupTrace
import dev.chungjungsoo.gptmobile.data.model.AppFeature
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.DebugMetric
import dev.chungjungsoo.gptmobile.data.model.LocalRuntimeBackend
import dev.chungjungsoo.gptmobile.data.model.ProfileLabel
import dev.chungjungsoo.gptmobile.data.model.encodeProfileLabels
import dev.chungjungsoo.gptmobile.data.model.parseProfileLabels
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val LOCAL_RESTORE_STALL_MS = 15 * 60_000L

@HiltViewModel
class SettingViewModelV2 @Inject constructor(
    private val settingRepository: SettingRepository,
    private val completeBackupManager: CompleteBackupManager,
    private val localRuntime: dev.chungjungsoo.gptmobile.data.localruntime.LocalRuntime,
    private val localFiles: dev.chungjungsoo.gptmobile.data.repository.LocalModelRepository? = null
) : ViewModel() {

    val locatedModelIds = (
        localFiles?.let { repository ->
            repository.observeAll().map { records ->
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    records.filter { record ->
                        record.status == dev.chungjungsoo.gptmobile.data.localmodel.LocalModelStatus.READY &&
                            try {
                                !repository.resolveDownloadedPath(record.catalogEntryId).isNullOrBlank()
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                false
                            }
                    }.map { it.catalogEntryId }.toSet()
                }
            }
        } ?: kotlinx.coroutines.flow.flowOf(emptySet<String>())
        ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    val platformState: StateFlow<List<PlatformV2>> = settingRepository.observePlatformV2s()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val providerConnections: StateFlow<List<ProviderConnection>> =
        settingRepository.observeProviderConnections()
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val localRuntimeState = localRuntime.state

    val localRuntimeBackend: StateFlow<LocalRuntimeBackend> = settingRepository.observeLocalRuntimeBackend()
        .stateIn(viewModelScope, SharingStarted.Eagerly, LocalRuntimeBackend.DEFAULT)

    val debugMode: StateFlow<Boolean> = settingRepository.observeDebugMode()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val featureSettings: StateFlow<AppFeatureSettings> = settingRepository.observeFeatureSettings()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppFeatureSettings())

    private val _backupStatus = MutableStateFlow(BackupStatus())
    val backupStatus: StateFlow<BackupStatus> = _backupStatus.asStateFlow()

    private val backupProtectionMutex = Mutex()
    private var backupOpenJob: Job? = null
    private var openTrace: BackupTrace? = null
    private var inspectionTrace: BackupTrace? = null
    private var operationTrace: BackupTrace? = null
    private val backupSelectionMutex = Mutex()
    private var exportSelection: CompleteBackupSelection? = null

    @Volatile private var restoreInspectionGeneration = 0L
    private var restoreInspectionJob: Job? = null
    private var restoreWatchdog: Job? = null
    private var backupOperationJob: Job? = null

    @Volatile private var backupOperationGeneration = 0L
    private val _backupUi = MutableStateFlow(BackupUiState(isBusy = true))
    val backupUi: StateFlow<BackupUiState> = _backupUi.asStateFlow()

    private val _dialogState = MutableStateFlow(DialogState())
    val dialogState: StateFlow<DialogState> = _dialogState.asStateFlow()

    private val _uiEvent = MutableSharedFlow<UiEvent>(extraBufferCapacity = 1)
    val uiEvent: SharedFlow<UiEvent> = _uiEvent.asSharedFlow()

    init {
        fetchPlatforms()
        viewModelScope.launch {
            try {
                _backupStatus.value = completeBackupManager.getBackupStatus()
                val selection = completeBackupManager.savedSelection().forExport()
                val recent = completeBackupManager.recentBackups()
                _backupUi.update { it.copy(selection = selection, recentBackups = recent) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _backupUi.update { it.copy(message = "Saved backup settings could not be loaded.", isError = true) }
            } finally {
                _backupUi.update { it.copy(isBusy = false) }
            }
        }
    }

    fun refreshBackupStatus() {
        viewModelScope.launch {
            try {
                _backupStatus.value = completeBackupManager.getBackupStatus()
                val recent = completeBackupManager.recentBackups()
                _backupUi.update { it.copy(recentBackups = recent) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _backupUi.update { it.copy(message = "Backup history could not be refreshed.", isError = true) }
            }
        }
    }

    fun updateLocalRuntimeBackend(backend: LocalRuntimeBackend) {
        viewModelScope.launch {
            settingRepository.updateLocalRuntimeBackend(backend)
            _uiEvent.emit(UiEvent.ShowToast("Local inference engine set to ${backend.displayName}"))
        }
    }

    fun updateDebugMode(enabled: Boolean) {
        viewModelScope.launch {
            try {
                settingRepository.updateDebugMode(enabled)
                _uiEvent.emit(UiEvent.ShowToast(if (enabled) "Debug Mode enabled" else "Debug Mode disabled"))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _uiEvent.emit(UiEvent.ShowToast("Could not save Debug Mode. Try again."))
            }
        }
    }

    fun resetConversationOverrides(id: Int) {
        viewModelScope.launch {
            settingRepository.mutateFeatureSettings { current -> current.copy(conversationReasoning = current.conversationReasoning - id, conversationDelegation = current.conversationDelegation - id) }
        }
    }

    fun applyExperiencePreset(name: String) {
        viewModelScope.launch {
            settingRepository.mutateFeatureSettings { current ->
                when (name) {
                    "Quiet" -> current.copy(responseNotifications = false, responseAnimation = false, backgroundGeneration = true)
                    "Battery saver" -> current.copy(backgroundGeneration = false, parallelSearch = true, responseAnimation = false, localIdleMinutes = 1)
                    else -> current.copy(smoothStreaming = true, backgroundGeneration = true, responseNotifications = true, parallelSearch = true, localIdleMinutes = 10)
                }
            }
        }
    }

    fun updateQuestionFrequency(value: dev.chungjungsoo.gptmobile.data.model.QuestionFrequency) {
        viewModelScope.launch { settingRepository.mutateFeatureSettings { it.copy(questionFrequency = value) } }
    }

    fun updateReadiness(transform: (dev.chungjungsoo.gptmobile.data.readiness.ReadinessSettings) -> dev.chungjungsoo.gptmobile.data.readiness.ReadinessSettings) {
        viewModelScope.launch { settingRepository.mutateFeatureSettings { it.copy(readiness = transform(it.readiness)) } }
    }

    fun selectGitHubDefaultProfile(uid: String?) {
        viewModelScope.launch { settingRepository.mutateFeatureSettings { it.copy(githubDefaultProfileUid = uid) } }
    }

    private fun savePreference(label: String, action: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _uiEvent.emit(UiEvent.ShowToast("Could not update $label. Try again."))
            }
        }
    }

    fun updateReadingComfort(transform: (dev.chungjungsoo.gptmobile.data.model.ReadingComfortSettings) -> dev.chungjungsoo.gptmobile.data.model.ReadingComfortSettings) {
        savePreference("Reading Comfort") {
            settingRepository.mutateFeatureSettings { it.copy(readingComfort = transform(it.readingComfort)) }
        }
    }

    fun setUltraIntelligenceEnabled(enabled: Boolean) {
        savePreference("Ultra mode") {
            settingRepository.mutateFeatureSettings { it.copy(ultraIntelligenceEnabled = enabled) }
        }
    }

    fun updateOverview(enabled: Boolean) {
        savePreference("Overview") {
            settingRepository.mutateFeatureSettings { it.copy(showSettingsOverview = enabled) }
        }
    }

    fun updateGatewayPlugin(enabled: Boolean) {
        savePreference("Gateway") {
            settingRepository.mutateFeatureSettings { it.copy(gatewayPluginEnabled = enabled) }
        }
    }

    private val localPluginChanges = Mutex()

    fun updateLocalPlugin(enabled: Boolean) {
        savePreference("Local Models") {
            // Do not let a quick re-enable race the previous engine shutdown.
            localPluginChanges.withLock {
                settingRepository.mutateFeatureSettings { it.copy(localModelsEnabled = enabled) }
                if (!enabled) {
                    localRuntime.cancelActive()
                    localRuntime.unloadEngine()
                }
            }
        }
    }

    fun updateFeature(feature: AppFeature, enabled: Boolean) {
        savePreference(feature.title) {
            settingRepository.mutateFeatureSettings { it.withFeature(feature, enabled) }
            val state = if (enabled) "enabled" else "disabled"
            _uiEvent.emit(UiEvent.ShowToast("${feature.title} $state"))
        }
    }

    fun updateNetworkHeaderDiagnostics(enabled: Boolean) {
        viewModelScope.launch {
            settingRepository.mutateFeatureSettings { it.copy(diagnosticNetworkHeaders = enabled) }
        }
    }
    fun updateDebugMetric(metric: DebugMetric, enabled: Boolean) {
        viewModelScope.launch {
            settingRepository.mutateFeatureSettings { it.withDebugMetric(metric, enabled) }
        }
    }

    fun fetchPlatforms() {
        viewModelScope.launch {
            settingRepository.fetchPlatformV2s()
        }
    }

    fun addPlatform(platform: PlatformV2) {
        viewModelScope.launch {
            settingRepository.addPlatformV2(platform)
        }
    }

    fun addPlatform(
        platform: PlatformV2,
        newConnection: ProviderConnection?,
        credential: String?
    ) {
        viewModelScope.launch {
            val connection = newConnection?.let {
                settingRepository.addProviderConnection(it, credential)
            }
            val profileOwnsCredential = platform.compatibleType == dev.chungjungsoo.gptmobile.data.model.ClientType.FREE && dev.chungjungsoo.gptmobile.data.model.FreeAiProvider.fromApiUrl(platform.apiUrl)?.acceptsUserToken == true
            val profileToSave = platform.copy(
                providerConnectionUid = connection?.uid ?: platform.providerConnectionUid,
                apiUrl = if (platform.compatibleType == dev.chungjungsoo.gptmobile.data.model.ClientType.FREE) {
                    platform.apiUrl
                } else if (connection != null || platform.providerConnectionUid != null) {
                    ""
                } else {
                    platform.apiUrl
                },
                token = if (!profileOwnsCredential && (connection != null || platform.providerConnectionUid != null)) null else platform.token,
                secretRef = if (!profileOwnsCredential && (connection != null || platform.providerConnectionUid != null)) null else platform.secretRef
            )
            synchronizeLinkedLabelColors(profileToSave)
            if (profileToSave.compatibleType == dev.chungjungsoo.gptmobile.data.model.ClientType.LITERT_LM && !dev.chungjungsoo.gptmobile.RuntimePlugin.LOCAL.available) {
                _uiEvent.emit(UiEvent.ShowToast(dev.chungjungsoo.gptmobile.RuntimePlugin.LOCAL.guidance))
                return@launch
            }
            dev.chungjungsoo.gptmobile.data.localmodel.PendingLocalActivation.save(settingRepository, profileToSave)
        }
    }

    private suspend fun synchronizeLinkedLabelColors(profile: PlatformV2) {
        val desiredColors = parseProfileLabels(profile.labels)
            .associateBy(ProfileLabel::key)
        if (desiredColors.isEmpty()) return

        settingRepository.fetchPlatformV2s().forEach { existing ->
            val currentLabels = parseProfileLabels(existing.labels)
            val linked = currentLabels.map { current ->
                desiredColors[current.key]
                    ?.colorHex
                    ?.let { current.copy(colorHex = it) }
                    ?: current
            }
            val encoded = encodeProfileLabels(linked)
            if (encoded != existing.labels) {
                settingRepository.updatePlatformV2(existing.copy(labels = encoded))
            }
        }
    }

    suspend fun providerKeys(uid: String): List<String> =
        dev.chungjungsoo.gptmobile.data.network.ApiCredentialRotator.parseKeys(settingRepository.getProviderCredentials(uid))

    suspend fun saveProviderSettings(connection: ProviderConnection, keys: List<String>) {
        settingRepository.updateProviderConnection(connection, dev.chungjungsoo.gptmobile.data.network.ApiCredentialRotator.formatKeys(keys))
    }

    fun updateProviderConnection(connection: ProviderConnection, credential: String? = null) {
        viewModelScope.launch {
            settingRepository.updateProviderConnection(connection, credential)
        }
    }

    fun deleteProviderConnection(connection: ProviderConnection) {
        viewModelScope.launch {
            try {
                check(settingRepository.deleteProviderConnection(connection))
                _uiEvent.emit(UiEvent.ShowToast("Provider deleted. Conversation history was kept."))
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _uiEvent.emit(UiEvent.ShowToast("Could not delete the provider. Please try again."))
            }
        }
    }

    private val _pendingProviderActivation = MutableStateFlow<PlatformV2?>(null)
    val pendingProviderActivation = _pendingProviderActivation.asStateFlow()

    private val _providerSaving = MutableStateFlow(false)
    val providerSaving = _providerSaving.asStateFlow()
    private val _starterError = MutableStateFlow<String?>(null)
    val starterError = _starterError.asStateFlow()
    private var draftStarterUid: String? = null

    fun dismissProviderActivation() {
        if (_providerSaving.value) return
        _pendingProviderActivation.value = null
        draftStarterUid = null
    }

    private fun saveProvider(action: suspend () -> Unit) {
        if (!_providerSaving.compareAndSet(false, true)) return
        _starterError.value = null
        viewModelScope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                val message = "Couldn’t save the model. Please try again."
                _starterError.value = message
                _uiEvent.emit(UiEvent.ShowToast(message))
            } finally {
                _providerSaving.value = false
            }
        }
    }

    fun confirmProviderActivation() {
        val profile = _pendingProviderActivation.value ?: return
        saveProvider {
            // First-use consent happens before creating anything. Cancel leaves a fresh install clean.
            if (draftStarterUid == profile.uid) {
                val existing = freeStarter(settingRepository.fetchPlatformV2s())
                if (existing == null) {
                    settingRepository.acceptProviderActivation(profile)
                    settingRepository.addPlatformV2(profile)
                } else if (!existing.enabled) {
                    // A restore or another screen created a profile while approval was open.
                    // Its own model and consent scope must be shown to the user.
                    draftStarterUid = null
                    _pendingProviderActivation.value = existing.copy(enabled = true)
                    return@saveProvider
                }
            } else {
                settingRepository.acceptProviderActivation(profile)
                settingRepository.updatePlatformV2(profile)
            }
            draftStarterUid = null
            _pendingProviderActivation.value = null
        }
    }

    fun setFreeStarterEnabled(enabled: Boolean) {
        if (_pendingProviderActivation.value != null) return
        saveProvider {
            val provider = dev.chungjungsoo.gptmobile.data.model.FreeAiProvider.default
            if (enabled && !provider.isAvailable) return@saveProvider
            val existing = freeStarter(settingRepository.fetchPlatformV2s())
            if ((existing?.enabled == true) == enabled) return@saveProvider
            val profile = existing?.copy(enabled = enabled) ?: provider.applyTo(
                PlatformV2(name = provider.displayName, timeout = 300, providerConnectionUid = dev.chungjungsoo.gptmobile.data.free.FreeModelCatalog.CONNECTION_UID)
            ).copy(enabled = true)
            if (enabled && settingRepository.providerActivationRequired(profile)) {
                draftStarterUid = profile.uid.takeIf { existing == null }
                _pendingProviderActivation.value = profile
            } else if (existing == null) {
                settingRepository.addPlatformV2(profile)
            } else {
                settingRepository.updatePlatformV2(profile)
            }
        }
    }

    fun updatePlatform(platform: PlatformV2) {
        viewModelScope.launch {
            if (platform.enabled && platform.compatibleType == dev.chungjungsoo.gptmobile.data.model.ClientType.LITERT_LM && !dev.chungjungsoo.gptmobile.RuntimePlugin.LOCAL.available) {
                _uiEvent.emit(UiEvent.ShowToast(dev.chungjungsoo.gptmobile.RuntimePlugin.LOCAL.guidance))
            } else if (platform.enabled && settingRepository.providerActivationRequired(platform)) {
                _pendingProviderActivation.value = platform
            } else {
                settingRepository.updatePlatformV2(platform)
            }
        }
    }

    fun deletePlatform(platform: PlatformV2) {
        viewModelScope.launch {
            settingRepository.deletePlatformV2(platform)
        }
    }

    fun togglePlatformEnabled(platformId: Int) {
        val platform = platformState.value.find { it.id == platformId }
        platform?.let { target ->
            val updated = target.copy(enabled = !target.enabled)
            updatePlatform(updated)
        }
    }

    fun togglePlatformFavorite(platformId: Int) {
        val platform = platformState.value.find { it.id == platformId }
        platform?.let { target ->
            val updated = target.copy(isFavorite = !target.isFavorite)
            updatePlatform(updated)
        }
    }

    fun openThemeDialog() = _dialogState.update { it.copy(isThemeDialogOpen = true) }

    fun closeThemeDialog() = _dialogState.update { it.copy(isThemeDialogOpen = false) }

    fun openDeleteDialog(platformId: Int) = _dialogState.update {
        it.copy(
            isDeleteDialogOpen = true,
            platformToDelete = platformId
        )
    }

    fun closeDeleteDialog() = _dialogState.update {
        it.copy(
            isDeleteDialogOpen = false,
            platformToDelete = null
        )
    }

    fun confirmDelete() {
        _dialogState.value.platformToDelete?.let { platformId ->
            val platform = platformState.value.find { it.id == platformId }
            platform?.let { deletePlatform(it) }
        }
        closeDeleteDialog()
    }

    fun openBackupRestoreDialog() {
        if (_backupUi.value.isWorking) {
            _dialogState.update { it.copy(isBackupRestoreDialogOpen = true) }
            return
        }
        if (_backupUi.value.isBusy) return
        refreshBackupStatus()
        _dialogState.update { it.copy(isBackupRestoreDialogOpen = true) }
        _backupUi.update { it.copy(isBusy = true, isLoadingProtection = true) }
        val trace = BackupTrace.begin(BackupAction.OPEN)
        openTrace = trace
        val loading = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val protection = backupProtectionMutex.withLock { completeBackupManager.savedProtection() }
                if (isActive) {
                    trace?.finish(BackupSignal.SUCCEEDED)
                    _backupUi.update { it.copy(passwordProtectionEnabled = protection.enabled, backupPassword = protection.password) }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                trace?.finish(BackupSignal.FAILED, backupFailureKind(error))
                if (isActive) _backupUi.update { it.copy(passwordProtectionEnabled = true, backupPassword = "", message = "Could not load saved backup password. Enter it again.", isError = true) }
            } finally {
                trace?.finish(BackupSignal.CANCELLED)
                if (isActive) _backupUi.update { it.copy(isBusy = false, isLoadingProtection = false) }
            }
        }
        backupOpenJob = loading
        loading.start()
        if (loading.isActive) {
            viewModelScope.launch {
                delay(15_000L)
                if (backupOpenJob === loading && _backupUi.value.isLoadingProtection) {
                    trace?.finish(BackupSignal.TIMED_OUT, BackupFailure.TIMEOUT)
                    loading.cancel()
                    _backupUi.update {
                        it.copy(
                            isBusy = false,
                            isLoadingProtection = false,
                            passwordProtectionEnabled = true,
                            backupPassword = "",
                            isError = true,
                            message = "Saved backup settings did not respond. You can still open a backup or enter a new export password."
                        )
                    }
                }
            }
        }
    }

    private suspend fun saveBackupProtection() {
        val state = _backupUi.value
        completeBackupManager.saveProtection(BackupProtection(state.passwordProtectionEnabled, state.backupPassword))
    }

    private var pendingProtectionSave: Job? = null

    private fun persistBackupProtection() {
        pendingProtectionSave?.cancel()
        pendingProtectionSave = viewModelScope.launch {
            try {
                backupProtectionMutex.withLock { saveBackupProtection() }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _backupUi.update { it.copy(message = "Could not save backup password. Please try again.", isError = true) }
            }
        }
    }

    fun closeBackupRestoreDialog() {
        if (_backupUi.value.isWorking && !_backupUi.value.isRestoring) {
            _dialogState.update { it.copy(isBackupRestoreDialogOpen = false) }
            return
        }
        if (_backupUi.value.isLoadingProtection) {
            openTrace?.finish(BackupSignal.CANCELLED)
            backupOpenJob?.cancel()
            backupOpenJob = null
        } else if (_backupUi.value.isBusy) {
            return
        }
        invalidateRestoreInspection()
        val previous = exportSelection
        exportSelection = null
        _backupUi.update {
            BackupUiState(
                selection = previous ?: it.selection.forExport(),
                passwordProtectionEnabled = it.passwordProtectionEnabled,
                backupPassword = it.backupPassword,
                recentBackups = it.recentBackups
            )
        }
        _dialogState.update { it.copy(isBackupRestoreDialogOpen = false) }
    }

    fun updateLegacyBackupPassword(value: String) {
        if (!_backupUi.value.isBusy && !_backupUi.value.isWorking) {
            invalidateRestoreInspection()
            _backupUi.update { it.copy(legacyPassword = value, restorePreview = null, message = null, isError = false) }
        }
    }

    private fun invalidateRestoreInspection() {
        inspectionTrace?.finish(BackupSignal.CANCELLED)
        inspectionTrace = null
        restoreInspectionGeneration++
        restoreInspectionJob?.cancel()
        restoreInspectionJob = null
        restoreWatchdog?.cancel()
        restoreWatchdog = null
    }

    fun updateBackupPasswordProtection(enabled: Boolean) {
        if (!_backupUi.value.isBusy) {
            _backupUi.update { it.copy(passwordProtectionEnabled = enabled, message = null, isError = false) }
            persistBackupProtection()
        }
    }

    fun updateBackupPassword(value: String) {
        if (!_backupUi.value.isBusy) {
            _backupUi.update { it.copy(backupPassword = value, message = null, isError = false) }
            persistBackupProtection()
        }
    }

    private fun persistBackupSelection(selection: CompleteBackupSelection) {
        val export = selection.forExport()
        viewModelScope.launch {
            try {
                backupSelectionMutex.withLock { completeBackupManager.saveSelection(export) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _backupUi.update { it.copy(message = "Could not save backup selection. The current selection is still available for this backup.", isError = true) }
            }
        }
    }

    fun updateBackupSection(section: CompleteBackupSection, enabled: Boolean) {
        if (!_backupUi.value.isBusy && !_backupUi.value.isWorking) {
            val selected = _backupUi.value.selection.toggled(section, enabled)
            val next = selectionForCurrentAction(selected)
            _backupUi.update {
                it.copy(
                    selection = next,
                    passwordProtectionEnabled = it.passwordProtectionEnabled,
                    message = null,
                    isError = false
                )
            }
        }
    }

    fun updateBackupGroup(group: dev.chungjungsoo.gptmobile.data.backup.CompleteBackupGroup?, enabled: Boolean) {
        if (_backupUi.value.isBusy || _backupUi.value.isWorking) return
        val state = _backupUi.value
        val available = state.restorePreview?.available?.sections ?: CompleteBackupSelection.EXPORT_SECTIONS
        val members = group?.sections?.intersect(available) ?: available
        val next = selectionForCurrentAction(members.fold(state.selection) { selection, section -> selection.toggled(section, enabled) })
        _backupUi.update { it.copy(selection = next, message = null, isError = false) }
    }

    private fun selectionForCurrentAction(selection: CompleteBackupSelection): CompleteBackupSelection {
        val preview = _backupUi.value.restorePreview ?: return selection.forExport().also(::persistBackupSelection)
        return CompleteBackupSelection(preview.selectedSections(selection))
    }

    fun selectAllBackupSections() = updateBackupGroup(null, true)

    fun clearBackupSections() {
        if (!_backupUi.value.isBusy && !_backupUi.value.isWorking) {
            val empty = CompleteBackupSelection(emptySet())
            selectionForCurrentAction(empty)
            _backupUi.update {
                it.copy(selection = empty, message = null, isError = false)
            }
        }
    }

    fun prepareBackupPicker(restoring: Boolean): Boolean {
        val state = _backupUi.value
        if (state.isBusy || state.isWorking) return false
        if (!restoring && !state.canBackup) {
            _backupUi.update { it.copy(message = "Select backup contents and use a password with at least 8 characters when password encryption is on.", isError = true) }
            return false
        }
        invalidateRestoreInspection()
        _backupUi.update {
            it.copy(
                isBusy = true,
                message = null,
                isError = false,
                restorePreview = null,
                isInspectingRestore = false,
                restoreUri = null,
                legacyPassword = "",
                optionalLegacyPassword = false,
                selection = it.selection.forExport(),
                recoveryKeyUri = null,
                requiresRecoveryKey = false,
                requiresLegacyPassword = false
            )
        }
        return true
    }

    fun cancelBackupPicker() {
        if (_backupUi.value.isWorking) return
        resetBackupPicker()
    }

    private fun resetBackupPicker() {
        invalidateRestoreInspection()
        val previous = exportSelection
        exportSelection = null
        _backupUi.update {
            it.copy(
                isBusy = false,
                isWorking = false,
                isRestoring = false,
                bytesWritten = null,
                restoreProgress = null,
                restoreQuiet = false,
                restorePreview = null,
                isInspectingRestore = false,
                restoreUri = null,
                legacyPassword = "",
                optionalLegacyPassword = false,
                selection = previous ?: it.selection.forExport(),
                recoveryKeyUri = null,
                requiresRecoveryKey = false,
                requiresLegacyPassword = false
            )
        }
    }

    fun backupDestinationSelected(uri: Uri?) {
        if (uri == null) {
            cancelBackupPicker()
            return
        }
        val state = _backupUi.value
        if (state.selection.sections.isEmpty()) {
            _backupUi.update { it.copy(isBusy = false, message = "Select at least one backup section.", isError = true) }
            return
        }
        if (state.encryptBackup && (state.backupPassword.isBlank() || state.backupPassword.length < 8)) {
            _backupUi.update { it.copy(isBusy = false, message = "Use a backup password with at least 8 characters.", isError = true) }
            return
        }
        if (state.isWorking) return
        pendingProtectionSave?.cancel()
        runBackupOperation { generation, trace ->
            backupProtectionMutex.withLock { saveBackupProtection() }
            completeBackupManager.backup(
                uri,
                state.selection.forExport(),
                state.backupPassword.takeIf { state.encryptBackup },
                encrypt = state.encryptBackup
            ) { written ->
                _backupUi.update { ui ->
                    if (!ui.isWorking || ui.isRestoring || generation != backupOperationGeneration) throw CancellationException()
                    ui.copy(bytesWritten = written, workingMessage = "Saving backup…")
                }
                trace?.written(written)
            }
        }
    }

    fun restoreRecoveryKeySelected(uri: Uri?) {
        if (uri == null || _backupUi.value.restoreUri == null || _backupUi.value.isWorking || _backupUi.value.isBusy) return
        invalidateRestoreInspection()
        _backupUi.update { it.copy(recoveryKeyUri = uri, restorePreview = null, message = null, isError = false) }
        inspectRestore()
    }

    fun restoreRecentBackup(uri: String) {
        if (_backupUi.value.isBusy || _backupUi.value.isWorking) return
        _backupUi.update { it.copy(isBusy = true, message = null, isError = false) }
        restoreSourceSelected(Uri.parse(uri))
    }

    fun restoreSourceSelected(uri: Uri?) {
        if (_backupUi.value.isWorking) return
        if (uri == null) {
            cancelBackupPicker()
            return
        }
        invalidateRestoreInspection()
        if (exportSelection == null) exportSelection = _backupUi.value.selection.forExport()
        _backupUi.update {
            it.copy(
                isBusy = true,
                selection = exportSelection ?: it.selection,
                restorePreview = null,
                restoreUri = uri,
                optionalLegacyPassword = false,
                restoreProgress = RestoreProgress(RestorePhase.READING),
                isInspectingRestore = true,
                recoveryKeyUri = null,
                requiresRecoveryKey = false,
                requiresLegacyPassword = false,
                legacyPassword = "",
                message = null,
                isError = false
            )
        }
        inspectWithDeadline(30_000L, readingHeader = true) { generation, trace ->
            val requirement = completeBackupManager.restoreRequirement(uri)
            if (generation != restoreInspectionGeneration) return@inspectWithDeadline
            _backupUi.update {
                it.copy(
                    isBusy = false,
                    isInspectingRestore = false,
                    restoreProgress = null,
                    optionalLegacyPassword = requirement == RestoreRequirement.OPTIONAL_PASSWORD,
                    requiresLegacyPassword = requirement == RestoreRequirement.PASSWORD,
                    requiresRecoveryKey = requirement == RestoreRequirement.RECOVERY_KEY
                )
            }
            trace?.finish(BackupSignal.SUCCEEDED)
            // Never auto-unlock a password archive using the saved export preference.
            if (requirement == RestoreRequirement.NONE) inspectRestore()
        }
    }

    // The UI owns the idle timer. A blocked provider may ignore coroutine cancellation.
    // Real phase or byte changes reset the timer, so slow transfers can keep making progress.
    private fun watchRestoreProgress(timeoutMs: Long, trace: BackupTrace?, stalled: () -> Unit): Job = viewModelScope.launch {
        _backupUi.map { it.restoreProgress }.distinctUntilChanged().collectLatest { progress ->
            coroutineScope {
                // The transaction still owns the writer. Show a quiet interval even
                // when all diagnostic recording is off, without aborting a commit.
                launch {
                    delay(15_000L)
                    _backupUi.update { ui ->
                        if (ui.isWorking && ui.isRestoring && !ui.canCancelRestore && ui.restoreProgress == progress) {
                            ui.copy(restoreQuiet = true)
                        } else {
                            ui
                        }
                    }
                    trace?.quiet()
                }
                // Only a document provider or another database writer can stop responding.
                // Checking a large backup on this device is slow, not stuck.
                delay(if (progress?.phase?.local == true) maxOf(timeoutMs, LOCAL_RESTORE_STALL_MS) else timeoutMs)
                stalled()
            }
        }
    }

    private fun inspectWithDeadline(timeoutMs: Long, readingHeader: Boolean, block: suspend (Long, BackupTrace?) -> Unit) {
        val generation = ++restoreInspectionGeneration
        val trace = BackupTrace.begin(if (readingHeader) BackupAction.HEADER else BackupAction.PREVIEW)
        inspectionTrace = trace
        val deadline = watchRestoreProgress(timeoutMs, trace) {
            if (generation == restoreInspectionGeneration && _backupUi.value.isInspectingRestore) {
                trace?.finish(BackupSignal.TIMED_OUT, BackupFailure.TIMEOUT)
                val message = stalledRestoreMessage(_backupUi.value.restoreProgress?.phase)
                cancelBackupPicker()
                _backupUi.update {
                    it.copy(message = message, isError = true)
                }
            }
        }
        restoreWatchdog = deadline
        // A synchronous header result can start a nested preview on Main.immediate.
        // Publish the job first so an older header cannot overwrite that preview's handle.
        val inspection = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                block(generation, trace)
                trace?.finish(BackupSignal.SUCCEEDED)
            } catch (cancelled: CancellationException) {
                trace?.finish(BackupSignal.CANCELLED)
                // A provider or child job can cancel itself. We still own the busy state
                // unless cancellation came from a user action or a newer inspection.
                if (generation == restoreInspectionGeneration) {
                    resetBackupPicker()
                    _backupUi.update { it.copy(message = "Reading the backup was interrupted. Select the file again.", isError = true) }
                }
                throw cancelled
            } catch (error: Exception) {
                trace?.finish(BackupSignal.FAILED, backupFailureKind(error))
                if (generation == restoreInspectionGeneration) {
                    if (readingHeader) resetBackupPicker()
                    _backupUi.update {
                        it.copy(
                            isBusy = false,
                            isInspectingRestore = false,
                            restoreProgress = null,
                            legacyPassword = "",
                            message = backupFailureText(backupFailureMessage(error), it.restoreProgress?.phase.takeUnless { readingHeader }, backupFailureKind(error)),
                            isError = true
                        )
                    }
                }
            } finally {
                deadline.cancel()
            }
        }
        restoreInspectionJob = inspection
        inspection.start()
    }

    /** Preview is read-only; opening a file or unlocking it cannot authorize restoration. */
    fun inspectRestore() {
        val state = _backupUi.value
        val uri = state.restoreUri ?: return
        if (state.isBusy ||
            state.isWorking ||
            (state.requiresLegacyPassword && state.legacyPassword.isBlank()) ||
            (state.requiresRecoveryKey && state.recoveryKeyUri == null)
        ) {
            return
        }
        _backupUi.update {
            it.copy(isBusy = true, isInspectingRestore = true, restoreProgress = RestoreProgress(RestorePhase.READING), restorePreview = null, message = null, isError = false)
        }
        inspectWithDeadline(180_000L, readingHeader = false) { generation, trace ->
            val preview = completeBackupManager.previewRestore(uri, state.legacyPassword.takeIf(String::isNotEmpty), state.recoveryKeyUri) { progress ->
                _backupUi.update { ui ->
                    if (!ui.isInspectingRestore || generation != restoreInspectionGeneration) throw CancellationException()
                    ui.copy(restoreProgress = progress)
                }
                trace?.progress(progress)
            }
            if (generation == restoreInspectionGeneration) {
                _backupUi.update {
                    it.copy(
                        isBusy = false,
                        isInspectingRestore = false,
                        restorePreview = preview,
                        selection = CompleteBackupSelection(preview.selectedSections(it.selection)),
                        restoreProgress = null
                    )
                }
            }
        }
    }

    fun confirmRestore() {
        val state = _backupUi.value
        val uri = state.restoreUri ?: return
        if (state.isBusy || state.isWorking) return
        if (state.requiresLegacyPassword && state.legacyPassword.isBlank()) {
            _backupUi.update {
                it.copy(message = "Enter the password used to encrypt this backup.", isError = true)
            }
            return
        }
        if (state.requiresRecoveryKey && state.recoveryKeyUri == null) return
        val preview = state.restorePreview
        if (preview == null || preview.selectedSections(state.selection).isEmpty()) {
            _backupUi.update { it.copy(message = "Preview the backup and select available contents before restoring.", isError = true) }
            return
        }
        _backupUi.update { it.copy(restoreUri = null, legacyPassword = "", isBusy = true) }
        runBackupOperation(restoring = true) { generation, trace ->
            val password = state.legacyPassword.takeIf(String::isNotEmpty)
            // Drain earlier preference writes, but never hold the preference lock while a
            // document provider may be blocked. The manager serializes the restore itself.
            if (state.selection.includes(CompleteBackupSection.SETTINGS)) backupProtectionMutex.withLock { Unit }
            // The next dialog open reloads export protection. A second vault read after
            // commit could leave the user stuck finishing an already successful restore.
            completeBackupManager.restoreReviewedWithProgress(
                uri,
                password,
                state.selection,
                state.recoveryKeyUri,
                preview
            ) { progress ->
                _backupUi.update { ui ->
                    if (!ui.isWorking || !ui.isRestoring || generation != backupOperationGeneration) throw CancellationException()
                    if (ui.restoreProgress == progress) ui else ui.copy(restoreProgress = progress, restoreQuiet = false)
                }
                trace?.progress(progress)
            }
        }
    }

    // A rotation can briefly leave the committed result without a host. Keep it until
    // one host claims it, even if the old collector was cancelled before delivery.
    private val _restoreCompleted = MutableStateFlow<BackupRestoreResult?>(null)
    val restoreCompleted = _restoreCompleted.asStateFlow()

    internal fun consumeRestoreCompletion(result: BackupRestoreResult): Boolean =
        _restoreCompleted.compareAndSet(result, null)

    fun cancelRestorePreparation() = stopRestorePreparation(stalled = false)

    private fun stalledRestoreMessage(phase: RestorePhase?): String = when {
        phase == RestorePhase.WAITING -> "The app database is busy. Wait for other work to finish and try again."
        phase?.local == true -> "This device needed too long to check the backup. Close other apps and try again."
        else -> "The backup stopped responding. Save a local copy and try again."
    }

    private fun stopRestorePreparation(stalled: Boolean) {
        // Compete atomically with the last progress update before the live transaction.
        // Do not wait on a stalled provider to give the user's screen back.
        while (true) {
            val state = _backupUi.value
            if (!state.canCancelRestore) return
            val message = if (stalled) stalledRestoreMessage(state.restoreProgress?.phase) else "Restore cancelled."
            if (_backupUi.compareAndSet(state, state.copy(isWorking = false, message = message, isError = stalled))) {
                operationTrace?.finish(if (stalled) BackupSignal.TIMED_OUT else BackupSignal.CANCELLED, if (stalled) BackupFailure.TIMEOUT else null)
                backupOperationGeneration++
                backupOperationJob?.cancel()
                resetBackupPicker()
                return
            }
        }
    }

    private fun runBackupOperation(restoring: Boolean = false, operation: suspend (Long, BackupTrace?) -> BackupRestoreResult) {
        if (_backupUi.value.isWorking) return
        val generation = ++backupOperationGeneration
        val trace = BackupTrace.begin(if (restoring) BackupAction.RESTORE else BackupAction.EXPORT)
        operationTrace = trace
        _backupUi.update {
            it.copy(
                isBusy = true,
                isWorking = true,
                isRestoring = restoring,
                restoreProgress = if (restoring) RestoreProgress(RestorePhase.READING) else null,
                message = null,
                isError = false,
                workingMessage = if (restoring) "Opening backup…" else "Preparing your backup…"
            )
        }
        val deadline = if (restoring) {
            watchRestoreProgress(180_000L, trace) {
                if (generation == backupOperationGeneration) stopRestorePreparation(stalled = true)
            }
        } else {
            // Preparation has no byte count. Bound it separately so a blocked vault or
            // database cannot leave the dialog busy forever, even before the first write.
            val personalOnly = _backupUi.value.selection.sections.all {
                it == CompleteBackupSection.MEMORY || it == CompleteBackupSection.HEALTH_DATA
            }
            val preparationLimit = if (personalOnly) 180_000L else 15 * 60_000L
            viewModelScope.launch {
                _backupUi.map { it.bytesWritten }.distinctUntilChanged().collectLatest { bytes ->
                    coroutineScope {
                        if (trace != null) {
                            launch {
                                delay(15_000L)
                                trace.quiet()
                            }
                        }
                        delay(if (bytes == null) preparationLimit else 180_000L)
                        if (generation == backupOperationGeneration) stopExport(stalled = true)
                    }
                }
            }
        }
        restoreWatchdog = deadline
        val operationJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = operation(generation, trace)
                if (generation != backupOperationGeneration) return@launch
                trace?.finish(if (result.success) BackupSignal.SUCCEEDED else BackupSignal.FAILED, result.failure)
                _backupUi.update {
                    it.copy(
                        message = if (result.success) result.message else backupFailureText(result.message, result.failedAt, result.failure),
                        isError = !result.success,
                        legacyPassword = ""
                    )
                }
                refreshBackupStatus()
                if (result.success) {
                    fetchPlatforms()
                    if (restoring) {
                        // Unlock the completed dialog before notifying the host to close it.
                        resetBackupPicker()
                        _restoreCompleted.value = result
                    }
                }
                if (!restoring && !_dialogState.value.isBackupRestoreDialogOpen) {
                    _uiEvent.emit(UiEvent.ShowToast(result.message))
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                trace?.finish(BackupSignal.FAILED, backupFailureKind(error))
                if (generation == backupOperationGeneration) {
                    _backupUi.update { it.copy(message = backupFailureMessage(error), isError = true) }
                }
            } finally {
                trace?.finish(BackupSignal.CANCELLED)
                deadline.cancel()
                if (generation == backupOperationGeneration) resetBackupPicker()
            }
        }
        backupOperationJob = operationJob
        operationJob.start()
    }

    fun cancelExport() = stopExport(stalled = false)

    private fun stopExport(stalled: Boolean) {
        val state = _backupUi.value
        if (!state.isWorking || state.isRestoring) return
        operationTrace?.finish(if (stalled) BackupSignal.TIMED_OUT else BackupSignal.CANCELLED, if (stalled) BackupFailure.TIMEOUT else null)
        backupOperationGeneration++
        backupOperationJob?.cancel()
        resetBackupPicker()
        val message = if (stalled && state.bytesWritten == null) {
            "Backup preparation timed out. Your data is still on this device. Try again with fewer sections."
        } else if (stalled) {
            "The destination stopped responding. The file may be incomplete. Try a new file on this device."
        } else {
            "Backup cancelled. Discard any incomplete file."
        }
        _backupUi.update { it.copy(message = message, isError = stalled) }
        if (!_dialogState.value.isBackupRestoreDialogOpen) _uiEvent.tryEmit(UiEvent.ShowToast(message))
    }

    data class BackupUiState(
        val selection: CompleteBackupSelection = CompleteBackupSelection(),
        val passwordProtectionEnabled: Boolean = false,
        val backupPassword: String = "",
        val legacyPassword: String = "",
        val requiresLegacyPassword: Boolean = false,
        val optionalLegacyPassword: Boolean = false,
        val restorePreview: BackupRestorePreview? = null,
        val isInspectingRestore: Boolean = false,
        val isBusy: Boolean = false,
        val isLoadingProtection: Boolean = false,
        val isWorking: Boolean = false,
        val isRestoring: Boolean = false,
        val restoreProgress: RestoreProgress? = null,
        val workingMessage: String = "Working…",
        val bytesWritten: Long? = null,
        val restoreUri: Uri? = null,
        val recoveryKeyUri: Uri? = null,
        val requiresRecoveryKey: Boolean = false,
        val recentBackups: List<dev.chungjungsoo.gptmobile.data.backup.RecentBackup> = emptyList(),
        val message: String? = null,
        val isError: Boolean = false,
        val restoreQuiet: Boolean = false
    ) {
        val canCancelRestore: Boolean
            get() = isWorking &&
                isRestoring &&
                restoreProgress?.phase in setOf(
                    RestorePhase.READING,
                    RestorePhase.CONVERTING,
                    RestorePhase.DECRYPTING,
                    RestorePhase.EXTRACTING,
                    RestorePhase.VERIFYING,
                    RestorePhase.PREPARING,
                    RestorePhase.WAITING
                )
        val encryptBackup: Boolean
            get() = passwordProtectionEnabled || selection.requiresEncryption
        val canBackup: Boolean
            get() = !isBusy &&
                !isWorking &&
                selection.sections.isNotEmpty() &&
                (!encryptBackup || (backupPassword.isNotBlank() && backupPassword.length >= 8))
    }

    sealed interface UiEvent {
        data class ShowToast(val message: String) : UiEvent
    }

    data class DialogState(
        val isThemeDialogOpen: Boolean = false,
        val isDeleteDialogOpen: Boolean = false,
        val platformToDelete: Int? = null,
        val isBackupRestoreDialogOpen: Boolean = false
    )
}
