package dev.chungjungsoo.gptmobile.presentation.ui.main

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.presentation.StartupRecoveryGate
import dev.chungjungsoo.gptmobile.presentation.common.Route
import dev.chungjungsoo.gptmobile.presentation.ui.startscreen.OnboardingStore
import dev.chungjungsoo.gptmobile.presentation.ui.startscreen.WelcomeDestination
import dev.chungjungsoo.gptmobile.presentation.ui.startscreen.welcomeDestination
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@HiltViewModel
class MainViewModel @Inject constructor(
    private val settingRepositoryProvider: javax.inject.Provider<SettingRepository>,
    private val savedState: androidx.lifecycle.SavedStateHandle,
    private val onboarding: OnboardingStore,
    private val backups: javax.inject.Provider<dev.chungjungsoo.gptmobile.data.backup.CompleteBackupManager>
) : ViewModel() {

    sealed class SplashEvent(val startDestination: String) {
        data object OpenIntro : SplashEvent(Route.GET_STARTED)
        data object OpenSetup : SplashEvent(Route.SETUP_ROUTE)
        data object OpenHome : SplashEvent(Route.CHAT_LIST)
        data object OpenMigrate : SplashEvent(Route.MIGRATE_V2)
    }

    private val _isReady: MutableStateFlow<Boolean> = MutableStateFlow(false)
    val isReady: StateFlow<Boolean> = _isReady.asStateFlow()
    private val _startupError = MutableStateFlow<String?>(null)
    val startupError: StateFlow<String?> = _startupError.asStateFlow()

    private val _event: MutableSharedFlow<SplashEvent> = MutableSharedFlow(replay = 1)
    val event: SharedFlow<SplashEvent> = _event.asSharedFlow()

    private var startupJob: kotlinx.coroutines.Job? = null
    private val navigation = NotificationNavigationQueue(savedState)
    val pendingNavigation = navigation.pending
    fun enqueueNavigation(route: String, identity: String = java.util.UUID.randomUUID().toString()) = navigation.enqueue(route, identity)
    fun consumeNavigation(event: String) = navigation.consume(event)

    internal fun observePresentationSettings() = settingRepositoryProvider.get().observeFeatureSettings()

    init {
        retryStartup()
    }
    fun retryStartup() {
        if (startupJob?.isActive == true) return
        _startupError.value = null
        startupJob = viewModelScope.launch {
            try {
                StartupRecoveryGate.retry()
                StartupRecoveryGate.await()
                var progress = onboarding.read()
                if (!progress.initialized) {
                    val existingInstallation = onboarding.isExistingInstallation()
                    progress = onboarding.update { it.initializeForStartup(existingInstallation) }
                }
                if (progress.restorePending) {
                    val committed = backups.get().lastCommittedRestoreIdentity()
                    progress = onboarding.update { it.reconcileRestore(committed) }
                }
                // A starter profile is not proof the user has seen the introduction. Let
                // the tour load its own optional actions without making splash wait on providers.
                val destination = if (!progress.completed) {
                    WelcomeDestination.INTRODUCTION
                } else {
                    val settings = settingRepositoryProvider.get()
                    val hasLegacyProfiles = settings.fetchPlatforms().any { it.enabled || it.token != null }
                    welcomeDestination(progress, settings.fetchPlatformV2s().any { it.enabled }, hasLegacyProfiles)
                }
                when (destination) {
                    WelcomeDestination.INTRODUCTION -> sendSplashEvent(SplashEvent.OpenIntro)
                    WelcomeDestination.SETUP -> sendSplashEvent(SplashEvent.OpenSetup)
                    WelcomeDestination.MIGRATION -> sendSplashEvent(SplashEvent.OpenMigrate)
                    WelcomeDestination.HOME -> sendSplashEvent(SplashEvent.OpenHome)
                }
                setAsReady()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _startupError.value = dev.chungjungsoo.gptmobile.data.security.DiagnosticRedactor.redact("${failure.javaClass.simpleName}: ${failure.message.orEmpty().take(2000)}")
                dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("Startup", "RECOVERY_FAILED · ${failure.javaClass.simpleName}", "E")
            }
        }
    }

    private suspend fun sendSplashEvent(event: SplashEvent) {
        _event.emit(event)
    }

    private fun setAsReady() {
        _isReady.update { true }
    }
}
