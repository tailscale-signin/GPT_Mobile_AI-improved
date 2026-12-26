package dev.chungjungsoo.gptmobile.presentation.ui.startscreen

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chungjungsoo.gptmobile.data.backup.CompleteBackupManager
import dev.chungjungsoo.gptmobile.data.database.dao.ChatRoomV2Dao
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal data class OnboardingUiState(
    val progress: OnboardingProgress? = null,
    val hasLocalData: Boolean = false,
    val saving: Boolean = false,
    val error: String? = null
)

@HiltViewModel
internal class OnboardingViewModel @Inject constructor(
    private val store: OnboardingStore,
    private val settings: SettingRepository,
    private val chats: ChatRoomV2Dao,
    private val backups: CompleteBackupManager
) : ViewModel() {
    private val mutable = MutableStateFlow(OnboardingUiState())
    val state = mutable.asStateFlow()
    private var reloading = false
    private var restoreAfterReload: ((WelcomeDestination) -> Unit)? = null

    init {
        reload()
    }

    fun reload() = runChange(reload = true) {
        val progress = store.read()
        mutable.value = mutable.value.copy(
            progress = progress,
            hasLocalData = settings.fetchPlatformV2s().isNotEmpty() ||
                settings.fetchPlatforms().any { it.enabled || it.token != null } ||
                settings.fetchProviderConnections().isNotEmpty() ||
                chats.hasSavedChats() ||
                backups.hasSavedSettings()
        )
    }

    fun goToPage(page: Int) = runChange {
        mutable.value = mutable.value.copy(progress = store.update { it.atPage(page) })
    }

    fun finish(onFinished: () -> Unit) = runChange {
        mutable.value = mutable.value.copy(progress = store.update { it.complete() })
        onFinished()
    }

    /** Optional setup may have added a profile while the tour was on the back stack. */
    fun finishAndRoute(onFinished: (WelcomeDestination) -> Unit) = runChange {
        val hasProfiles = settings.fetchPlatformV2s().any { it.enabled }
        val hasLegacyProfiles = settings.fetchPlatforms().any { it.enabled || it.token != null }
        val progress = store.update { it.complete() }
        mutable.value = mutable.value.copy(progress = progress)
        onFinished(welcomeDestination(progress, hasProfiles, hasLegacyProfiles))
    }

    fun openBackupRestore(onOpen: () -> Unit) = runChange {
        val baseline = backups.lastCommittedRestoreIdentity()
        mutable.value = mutable.value.copy(progress = store.update { it.awaitingRestore(baseline) })
        onOpen()
    }

    /** Called only by the existing importer's committed completion event, never by a file picker. */
    fun restored(onFinished: (WelcomeDestination) -> Unit) {
        // A host recreated during restore can receive the commit while ON_RESUME
        // reloads the old tour state. Route once that read can no longer overwrite it.
        if (reloading) {
            restoreAfterReload = onFinished
            return
        }
        runChange {
            val progress = store.update { it.complete() }
            mutable.value = mutable.value.copy(progress = progress, hasLocalData = true)
            onFinished(welcomeDestination(progress, settings.fetchPlatformV2s().any { it.enabled }, settings.fetchPlatforms().any { it.enabled || it.token != null }))
        }
    }

    private fun runChange(reload: Boolean = false, block: suspend () -> Unit) {
        if (mutable.value.saving) return
        reloading = reload
        mutable.value = mutable.value.copy(saving = true, error = null)
        viewModelScope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutable.value = mutable.value.copy(error = "Introduction progress could not be saved. Please try again.")
            } finally {
                reloading = false
                val committed = restoreAfterReload
                restoreAfterReload = null
                mutable.value = mutable.value.copy(saving = false)
                if (committed != null && isActive) restored(committed)
            }
        }
    }
}
