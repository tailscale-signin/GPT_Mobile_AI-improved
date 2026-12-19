package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** A wake hint only. Every resumed preparation still acquires its original guards. */
internal object BackgroundPreparationSignal {
    private val epoch = MutableStateFlow(0L)
    val changes: StateFlow<Long> get() = epoch

    fun changed() {
        epoch.update { it + 1 }
    }
}
