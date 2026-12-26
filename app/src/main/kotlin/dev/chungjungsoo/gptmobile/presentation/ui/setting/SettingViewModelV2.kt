package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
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
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ProviderConnection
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@HiltViewModel
class SettingViewModelV2 @Inject constructor(
    private val settingRepository: SettingRepository,
    private val completeBackupManager: CompleteBackupManager,
    private val localRuntime: dev.chungjungsoo.gptmobile.data.localruntime.LocalRuntime
) : ViewModel() {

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
    private val backupSelectionMutex = Mutex()
    private var restoreInspectionGeneration = 0L
    private var restoreInspectionJob: Job? = null
    private var backupOperationJob: Job? = null

    @Volatile private var backupOperationGeneration = 0L
    private val _backupUi = MutableStateFlow(BackupUiState(isBusy = true))
    val backupUi: StateFlow<BackupUiState> = _backupUi.asStateFlow()

    private val _dialogState = MutableStateFlow(DialogState())
    val dialogState: StateFlow<DialogState> = _dialogState.asStateFlow()

    private val _uiEvent = MutableSharedFlow<UiEvent>()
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
            settingRepository.updateDebugMode(enabled)
            _uiEvent.emit(UiEvent.ShowToast(if (enabled) "Debug diagnostics HUD enabled" else "Debug diagnostics HUD disabled"))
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

    fun updateReadingComfort(transform: (dev.chungjungsoo.gptmobile.data.model.ReadingComfortSettings) -> dev.chungjungsoo.gptmobile.data.model.ReadingComfortSettings) {
        viewModelScope.launch { settingRepository.mutateFeatureSettings { it.copy(readingComfort = transform(it.readingComfort)) } }
    }

    fun setUltraIntelligenceEnabled(enabled: Boolean) {
        viewModelScope.launch { settingRepository.mutateFeatureSettings { it.copy(ultraIntelligenceEnabled = enabled) } }
    }

    fun updateFeature(feature: AppFeature, enabled: Boolean) {
        viewModelScope.launch {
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
        backupOpenJob = viewModelScope.launch {
            try {
                val protection = backupProtectionMutex.withLock { completeBackupManager.savedProtection() }
                if (isActive) _backupUi.update { it.copy(passwordProtectionEnabled = protection.enabled, backupPassword = protection.password) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (isActive) _backupUi.update { it.copy(backupPassword = "", message = "Could not load saved backup password. Enter it again.", isError = true) }
            } finally {
                if (isActive) _backupUi.update { it.copy(isBusy = false, isLoadingProtection = false) }
            }
        }
    }

    private suspend fun saveBackupProtection() {
        val state = _backupUi.value
        completeBackupManager.saveProtection(BackupProtection(state.passwordProtectionEnabled, state.backupPassword))
    }

    private fun persistBackupProtection() {
        viewModelScope.launch {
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
            backupOpenJob?.cancel()
            backupOpenJob = null
        } else if (_backupUi.value.isBusy) {
            return
        }
        _backupUi.update {
            BackupUiState(
                selection = it.selection.forExport(),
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
        restoreInspectionGeneration++
        restoreInspectionJob?.cancel()
        restoreInspectionJob = null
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
            val next = if (_backupUi.value.restorePreview != null) selected else selected.forExport()
            persistBackupSelection(next)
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
        val selected = group?.let { _backupUi.value.selection.toggled(it, enabled) }
            ?: if (enabled) CompleteBackupSelection.ALL else CompleteBackupSelection(emptySet())
        val next = if (_backupUi.value.restorePreview != null) selected else selected.forExport()
        persistBackupSelection(next)
        _backupUi.update { it.copy(selection = next, message = null, isError = false) }
    }

    fun selectAllBackupSections() = updateBackupGroup(null, true)

    fun clearBackupSections() {
        if (!_backupUi.value.isBusy && !_backupUi.value.isWorking) {
            val empty = CompleteBackupSelection(emptySet())
            persistBackupSelection(empty)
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
        _backupUi.update {
            it.copy(
                isBusy = false,
                isWorking = false,
                isRestoring = false,
                restoreProgress = null,
                restorePreview = null,
                isInspectingRestore = false,
                restoreUri = null,
                legacyPassword = "",
                selection = it.selection.forExport(),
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
        runBackupOperation {
            backupProtectionMutex.withLock { saveBackupProtection() }
            completeBackupManager.backup(
                uri,
                state.selection.forExport(),
                state.backupPassword.takeIf { state.encryptBackup },
                encrypt = state.encryptBackup
            )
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
        _backupUi.update {
            it.copy(
                isBusy = true,
                restorePreview = null,
                restoreUri = uri,
                isInspectingRestore = true,
                recoveryKeyUri = null,
                requiresRecoveryKey = false,
                requiresLegacyPassword = false,
                legacyPassword = "",
                message = null,
                isError = false
            )
        }
        inspectWithDeadline(30_000L, readingHeader = true) { generation ->
            val requirement = completeBackupManager.restoreRequirement(uri)
            if (generation != restoreInspectionGeneration) return@inspectWithDeadline
            _backupUi.update {
                it.copy(
                    isBusy = false,
                    isInspectingRestore = false,
                    requiresLegacyPassword = requirement == RestoreRequirement.PASSWORD,
                    requiresRecoveryKey = requirement == RestoreRequirement.RECOVERY_KEY
                )
            }
            // Never auto-unlock a password archive using the saved export preference.
            if (requirement == RestoreRequirement.NONE) inspectRestore()
        }
    }

    /** Keep the timeout independent of providers that block even after a coroutine is cancelled. */
    private fun inspectWithDeadline(timeoutMs: Long, readingHeader: Boolean, block: suspend (Long) -> Unit) {
        val generation = ++restoreInspectionGeneration
        val deadline = viewModelScope.launch {
            delay(timeoutMs)
            if (generation == restoreInspectionGeneration && _backupUi.value.isInspectingRestore) {
                cancelBackupPicker()
                _backupUi.update {
                    it.copy(message = "Reading the backup took too long. Save a local copy and try again.", isError = true)
                }
            }
        }
        restoreInspectionJob = viewModelScope.launch {
            try {
                block(generation)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (generation == restoreInspectionGeneration) {
                    _backupUi.update {
                        it.copy(
                            isBusy = false,
                            isInspectingRestore = false,
                            restoreUri = if (readingHeader) null else it.restoreUri,
                            legacyPassword = "",
                            message = error.localizedMessage?.takeIf(String::isNotBlank) ?: "Could not preview this backup.",
                            isError = true
                        )
                    }
                }
            } finally {
                deadline.cancel()
            }
        }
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
        _backupUi.update { it.copy(isBusy = true, isInspectingRestore = true, restorePreview = null, message = null, isError = false) }
        inspectWithDeadline(180_000L, readingHeader = false) { generation ->
            val preview = completeBackupManager.previewRestore(uri, state.legacyPassword.takeIf(String::isNotBlank), state.recoveryKeyUri)
            if (generation == restoreInspectionGeneration) {
                _backupUi.update { it.copy(isBusy = false, isInspectingRestore = false, restorePreview = preview) }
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
        if (state.selection.sections.isEmpty() || (state.requiresRecoveryKey && state.recoveryKeyUri == null)) return
        val preview = state.restorePreview
        if (preview == null || preview.selectedSections(state.selection).isEmpty()) {
            _backupUi.update { it.copy(message = "Preview the backup and select available contents before restoring.", isError = true) }
            return
        }
        _backupUi.update { it.copy(restoreUri = null, legacyPassword = "", isBusy = true) }
        runBackupOperation(restoring = true) { generation ->
            val password = state.legacyPassword.takeIf(String::isNotBlank)
            // Drain earlier preference writes, but never hold the preference lock while a
            // document provider may be blocked. The manager serializes the restore itself.
            backupProtectionMutex.withLock { Unit }
            val result = completeBackupManager.restoreReviewedWithProgress(
                uri,
                password,
                state.selection,
                state.recoveryKeyUri,
                preview
            ) { progress ->
                _backupUi.update { ui ->
                    if (!ui.isWorking || !ui.isRestoring || generation != backupOperationGeneration) throw CancellationException()
                    ui.copy(restoreProgress = progress)
                }
            }
            if (result.success && generation == backupOperationGeneration) {
                val protection = backupProtectionMutex.withLock { completeBackupManager.savedProtection() }
                if (generation == backupOperationGeneration) {
                    _backupUi.update { it.copy(passwordProtectionEnabled = protection.enabled, backupPassword = protection.password) }
                }
            }
            result
        }
    }

    private val _restoreCompleted = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val restoreCompleted = _restoreCompleted.asSharedFlow()

    fun cancelRestorePreparation() {
        // Compete atomically with the last progress update before the live transaction.
        // Do not wait on a stalled provider to give the user's screen back.
        while (true) {
            val state = _backupUi.value
            if (!state.canCancelRestore) return
            if (_backupUi.compareAndSet(state, state.copy(isWorking = false, message = "Restore cancelled."))) {
                backupOperationGeneration++
                backupOperationJob?.cancel()
                resetBackupPicker()
                return
            }
        }
    }

    private fun runBackupOperation(restoring: Boolean = false, operation: suspend (Long) -> BackupRestoreResult) {
        if (_backupUi.value.isWorking) return
        val generation = ++backupOperationGeneration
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
        backupOperationJob = viewModelScope.launch {
            try {
                val result = operation(generation)
                if (generation != backupOperationGeneration) return@launch
                _backupUi.update {
                    it.copy(
                        message = result.message,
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
                        _restoreCompleted.emit(Unit)
                    }
                }
                if (!restoring && !_dialogState.value.isBackupRestoreDialogOpen) {
                    _uiEvent.emit(UiEvent.ShowToast(result.message))
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (generation == backupOperationGeneration) {
                    _backupUi.update { it.copy(message = error.localizedMessage ?: "Backup or restore failed.", isError = true) }
                }
            } finally {
                if (generation == backupOperationGeneration) resetBackupPicker()
            }
        }
    }

    data class BackupUiState(
        val selection: CompleteBackupSelection = CompleteBackupSelection(),
        val passwordProtectionEnabled: Boolean = false,
        val backupPassword: String = "",
        val legacyPassword: String = "",
        val requiresLegacyPassword: Boolean = false,
        val restorePreview: BackupRestorePreview? = null,
        val isInspectingRestore: Boolean = false,
        val isBusy: Boolean = false,
        val isLoadingProtection: Boolean = false,
        val isWorking: Boolean = false,
        val isRestoring: Boolean = false,
        val restoreProgress: RestoreProgress? = null,
        val workingMessage: String = "Working…",
        val restoreUri: Uri? = null,
        val recoveryKeyUri: Uri? = null,
        val requiresRecoveryKey: Boolean = false,
        val recentBackups: List<dev.chungjungsoo.gptmobile.data.backup.RecentBackup> = emptyList(),
        val message: String? = null,
        val isError: Boolean = false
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
                    RestorePhase.PREPARING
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
