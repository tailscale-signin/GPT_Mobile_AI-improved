package dev.chungjungsoo.gptmobile.presentation.ui.chat

data class ChatPhotoDestination(
    val title: String,
    val detail: String,
    val allowPhoto: Boolean,
    val recipientCount: Int = 1,
    // Dismiss stale confirmations even when profiles share a display name.
    internal val selectedModels: List<Pair<String, String>> = emptyList(),
    internal val gateway: Boolean = false
)

class ChatPhotoSetupRequired : IllegalStateException("Install a local vision model to describe photos. Read text only is still available.")
