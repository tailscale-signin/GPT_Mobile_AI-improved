package dev.chungjungsoo.gptmobile.presentation.ui.startscreen

import dev.chungjungsoo.gptmobile.data.backup.BackupFailure
import dev.chungjungsoo.gptmobile.data.diagnostics.BackupAction
import dev.chungjungsoo.gptmobile.data.diagnostics.BackupSignal
import dev.chungjungsoo.gptmobile.data.diagnostics.traceBackupStep
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** A slow credential read must not keep the splash screen or introduction busy after restore. */
internal class WelcomeProfileLookup(private val scope: CoroutineScope) {
    private var active: Job? = null

    suspend fun destination(progress: OnboardingProgress, settings: SettingRepository): WelcomeDestination = read {
        val hasProfiles = settings.fetchPlatformV2s().any { it.enabled }
        val hasLegacyProfiles = !hasProfiles && settings.fetchPlatforms().any { it.enabled || it.token != null }
        welcomeDestination(progress, hasProfiles, hasLegacyProfiles)
    }

    // A platform keystore call may outlive cancellation. Keep it owned by the ViewModel,
    // limit each host to one read and give only the waiting caller authority to navigate.
    suspend fun <T : Any> read(block: suspend () -> T): T = traceBackupStep(BackupAction.PROFILES) { trace ->
        check(active?.isCompleted != false) { "The previous profile check is still finishing. Try again shortly." }
        val request = scope.async { block() }
        active = request
        try {
            withTimeoutOrNull(5_000L) { request.await() }
                ?: run {
                    trace?.finish(BackupSignal.TIMED_OUT, BackupFailure.TIMEOUT)
                    error("The profile check timed out. Please try again.")
                }
        } catch (_: CancellationException) {
            trace?.finish(BackupSignal.CANCELLED)
            currentCoroutineContext().ensureActive()
            error("The profile check was interrupted. Please try again.")
        } finally {
            request.cancel()
            if (request.isCompleted) active = null
        }
    }
}
