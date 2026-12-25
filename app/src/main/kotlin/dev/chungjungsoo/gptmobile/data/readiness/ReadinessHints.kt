package dev.chungjungsoo.gptmobile.data.readiness

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** UI sends only focus and an empty/non-empty bit; prewarm never sees draft text. */
enum class ComposerActivity { IDLE, FOCUSED, TYPING }

internal data class SelectedModels(val owner: String, val byProfile: Map<String, String>)

object ReadinessHints {
    private val conversation = MutableStateFlow<SelectedModels?>(null)
    internal val selectedModels = conversation.asStateFlow()

    /** An empty active selection explicitly suppresses fallback to previous rooms. */
    @Synchronized
    internal fun openConversation(owner: String) {
        conversation.value = SelectedModels(owner, emptyMap())
    }

    @Synchronized
    internal fun updateConversation(owner: String, models: Map<String, String>) {
        if (conversation.value?.owner != owner) return
        conversation.value = SelectedModels(
            owner,
            models.entries.asSequence()
                .filter { it.key.isNotBlank() && it.value.isNotBlank() }.take(4)
                .associate { it.key to it.value }
        )
    }

    @Synchronized
    internal fun closeConversation(owner: String) {
        if (conversation.value?.owner != owner) return
        selected.value = emptyList()
        conversation.value = null
    }

    private val network = MutableStateFlow(0L)
    val networkEpoch = network.asStateFlow()

    @Synchronized
    fun networkChanged() {
        network.value++
    }

    private val ready = MutableStateFlow(false)
    private val selected = MutableStateFlow<List<String>>(emptyList())
    private val activity = MutableStateFlow(ComposerActivity.IDLE)
    private val engaged = MutableStateFlow(false)
    private var focused = false
    private var hasDraft = false
    val uiReady = ready.asStateFlow()
    val profiles = selected.asStateFlow()
    val composerActivity = activity.asStateFlow()
    val composerEngaged = engaged.asStateFlow()

    fun usableUi() {
        ready.value = true
    }

    fun selectProfiles(ids: List<String>) {
        selected.value = ids.distinct().take(4)
    }

    @Synchronized
    fun composerFocusChanged(value: Boolean) {
        focused = value
        publishActivity()
    }

    @Synchronized
    fun composerDraftChanged(nonEmpty: Boolean) {
        hasDraft = nonEmpty
        publishActivity()
    }

    @Synchronized
    fun clearComposer() {
        focused = false
        hasDraft = false
        publishActivity()
    }

    private fun publishActivity() {
        // Typing after focus is NOT another warmup trigger: keep in-flight socket work alive.
        engaged.value = focused
        activity.value = when {
            !focused -> ComposerActivity.IDLE
            hasDraft -> ComposerActivity.TYPING
            else -> ComposerActivity.FOCUSED
        }
    }
}
