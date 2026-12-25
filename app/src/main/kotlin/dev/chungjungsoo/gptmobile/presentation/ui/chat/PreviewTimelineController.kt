package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskGroup

/**
 * Keeps the open timeline above the transcript. Scrolling its row out of view, or starting the next
 * queued request, neither closes the sheet nor touches generation; the sheet keeps the last update.
 */
@Stable
internal class PreviewTimelineController(openId: String? = null) {
    var openId by mutableStateOf(openId)
        private set
    var group by mutableStateOf<PreviewTaskGroup?>(null)
        private set
    var search by mutableStateOf<GitHubSearchActivity?>(null)

    fun open(selected: PreviewTaskGroup) {
        search = null
        openId = selected.id
        group = selected
    }

    /** Rows publish every projection. Only the open task is replaced, and only when it changed. */
    fun publish(groups: List<PreviewTaskGroup>) {
        val id = openId ?: return
        val latest = groups.firstOrNull { it.id == id } ?: return
        if (latest != group) group = latest
    }

    fun close() {
        openId = null
        group = null
        search = null
    }

    companion object {
        val Saver: Saver<PreviewTimelineController, String> = Saver(save = { it.openId.orEmpty() }, restore = { PreviewTimelineController(it.ifEmpty { null }) })
    }
}

internal val LocalPreviewTimeline = staticCompositionLocalOf<PreviewTimelineController?> { null }

/** Hosts at most one sheet for [owner]. A nested feed reuses the host that is already there. */
@Composable
internal fun PreviewTimelineHost(owner: Any? = null, content: @Composable () -> Unit) {
    if (LocalPreviewTimeline.current != null) {
        content()
        return
    }
    val controller = rememberSaveable(owner, saver = PreviewTimelineController.Saver) { PreviewTimelineController() }
    CompositionLocalProvider(LocalPreviewTimeline provides controller) {
        content()
        PreviewTimelineSlot(controller)
    }
}

/** Reads the open task here, so a live timeline never recomposes the transcript that hosts it. */
@Composable
private fun PreviewTimelineSlot(controller: PreviewTimelineController) {
    controller.group?.let { group -> PreviewTimelineSheet(group, controller.search, onClosed = controller::close) }
}
