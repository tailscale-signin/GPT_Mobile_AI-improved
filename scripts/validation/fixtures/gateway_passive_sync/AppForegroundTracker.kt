package dev.chungjungsoo.gptmobile.presentation

object AppForegroundTracker {
    val visibility = kotlinx.coroutines.flow.MutableStateFlow(false)
    val isBackgrounded get() = !visibility.value
}
