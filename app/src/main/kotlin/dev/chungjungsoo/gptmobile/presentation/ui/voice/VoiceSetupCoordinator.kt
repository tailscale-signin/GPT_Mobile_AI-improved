package dev.chungjungsoo.gptmobile.presentation.ui.voice

import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex

/** An unfinished first-run choice can reconcile; a completed choice never overrides later settings. */
internal class VoiceSetupCoordinator(
    private val preferences: VoicePreferenceStore,
    private val backendPreferences: VoiceBackendPreferenceStore,
    private val startDownload: (VoiceSetupPlan) -> Unit
) {
    private val gate = Mutex()
    private val mutableApplying = MutableStateFlow(false)
    val applying = mutableApplying.asStateFlow()
    private val mutableError = MutableStateFlow<String?>(null)
    val error = mutableError.asStateFlow()
    private val mutableTarget = MutableStateFlow<VoiceSetupPreset?>(null)
    val target = mutableTarget.asStateFlow()
    private val mutableForcedAlignmentTarget = MutableStateFlow<Boolean?>(null)
    val forcedAlignmentTarget = mutableForcedAlignmentTarget.asStateFlow()
    private val mutableTargetPlan = MutableStateFlow<VoiceSetupPlan?>(null)
    val targetPlan = mutableTargetPlan.asStateFlow()

    suspend fun select(plan: VoiceSetupPlan): Boolean = applySelection(plan)
    suspend fun select(preset: VoiceSetupPreset, forcedAlignment: Boolean = preset == VoiceSetupPreset.MULTILINGUAL): Boolean = select(preset.plan(forcedAlignment = forcedAlignment))
    suspend fun resumePending(): Boolean = applySelection(null)

    suspend fun abandon(): Boolean {
        if (!gate.tryLock()) return false
        mutableApplying.value = true
        try {
            val current = preferences.preferences.filterNotNull().first()
            if (!preferences.saveConfirmed(current.copy(setupSelection = VoiceSetupSelection.EXISTING, setupOperationId = null, setupForcedAlignment = false, setupInstallPlan = null), current)) {
                return fail("Manual Voice setup could not be saved. Try again.")
            }
            mutableTarget.value = null
            mutableForcedAlignmentTarget.value = null
            mutableTargetPlan.value = null
            mutableError.value = null
            return true
        } finally {
            mutableApplying.value = false
            gate.unlock()
        }
    }

    private suspend fun applySelection(requested: VoiceSetupPlan?): Boolean {
        if (!gate.tryLock()) return false
        mutableApplying.value = true
        mutableError.value = null
        if (requested != null) {
            mutableTarget.value = requested.preset
            mutableForcedAlignmentTarget.value = requested.forcedAlignment
            mutableTargetPlan.value = requested
        }
        try {
            val current = preferences.preferences.filterNotNull().first()
            if (requested == null && current.setupOperationId == null) return false
            val plan = requested ?: VoiceSetupPlan.restore(current) ?: return fail("This saved Voice setup is unavailable. Choose the setup again to continue.")
            val preset = plan.preset
            mutableTarget.value = preset
            mutableForcedAlignmentTarget.value = plan.forcedAlignment
            mutableTargetPlan.value = plan
            val pending = if (requested != null) {
                plan.preferences(current, UUID.randomUUID().toString()).also {
                    if (!preferences.saveConfirmed(it, current)) return fail("Your Voice setup could not be saved. Try the selection again.")
                }
            } else {
                current
            }
            val operationId = pending.setupOperationId ?: return fail("Choose a Voice setup to continue.")
            val expected = plan.preferences(pending, operationId).copy(
                recognitionComputeAutomatic = pending.recognitionComputeAutomatic,
                setupInstallPlan = pending.setupInstallPlan
            )
            if (expected != pending) {
                return fail("This unfinished Voice setup changed. Choose the setup again to continue.")
            }
            val backend = backendPreferences.state.filterNotNull().first()
            if (!backendPreferences.saveConfirmed(preset.backendPreferences(backend.value, pending.language), backend)) {
                return fail("The speech model choice could not be saved. Retry the Voice setup.")
            }
            // The journal is cleared only after both exact configurations have reached disk.
            // Reopening a completed setup must not restore the preset over later manual edits.
            if (!preferences.saveConfirmed(pending.copy(setupOperationId = null, setupInstallPlan = plan.install.identity), pending)) {
                return fail("Voice setup has not finished saving. Retry to keep both model choices together.")
            }
            startDownload(plan)
            return true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return fail("Voice setup could not finish. Retry the selected models.")
        } finally {
            mutableApplying.value = false
            gate.unlock()
        }
    }

    private fun fail(message: String): Boolean {
        mutableError.value = message
        return false
    }
}
