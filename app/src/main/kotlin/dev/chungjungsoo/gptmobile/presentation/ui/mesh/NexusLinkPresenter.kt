package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import android.graphics.BitmapFactory
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.chungjungsoo.gptmobile.studio.mesh.LinkEditor
import dev.chungjungsoo.gptmobile.studio.mesh.LinkGateway
import dev.chungjungsoo.gptmobile.studio.mesh.LinkPlan
import dev.chungjungsoo.gptmobile.studio.mesh.LinkSource
import dev.chungjungsoo.gptmobile.studio.mesh.LinkTransfer
import dev.chungjungsoo.gptmobile.studio.mesh.MeshRecord
import dev.chungjungsoo.gptmobile.studio.mesh.NexusLinkClient
import dev.chungjungsoo.gptmobile.studio.mesh.frameId
import dev.chungjungsoo.gptmobile.studio.mesh.linkFailure
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class LinkPage(val title: String) {
    CONNECT("Connect to Unreal"),
    PLAN("Send to Unreal"),
    REVIEW("Review transfer"),
    TRACK("Nexus Link")
}

/** All requests belong to the open sheet. Only an explicit Send or Resume may transfer mesh bytes. */
internal class NexusLinkPresenter(
    val row: MeshRecord,
    private val client: NexusLinkClient,
    private val scope: CoroutineScope
) {
    var page by mutableStateOf(LinkPage.CONNECT)
        private set
    var source by mutableStateOf<LinkSource?>(null)
        private set
    var job by mutableStateOf<LinkTransfer?>(null)
        private set
    var proposal by mutableStateOf<LinkTransfer?>(null)
        private set
    var pc by mutableStateOf<LinkGateway?>(null)
        private set
    var editor by mutableStateOf<LinkEditor?>(null)
        private set
    var choices by mutableStateOf(emptyList<LinkGateway>())
        private set
    var plan by mutableStateOf<LinkPlan?>(null)
    var detail by mutableStateOf<String?>(null)
    var error by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
        private set
    var progress by mutableStateOf(false)
        private set
    var before by mutableStateOf<ImageBitmap?>(null)
        private set
    var after by mutableStateOf<ImageBitmap?>(null)
        private set
    private var running: Job? = null
    private var opened = false

    private fun launch(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        detail = null
        running = scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = linkFailure(failure)
            } finally {
                busy = false
                progress = false
            }
        }
    }

    fun pause() {
        running?.cancel()
        detail = "Tracking paused. Refresh to check the last confirmed position on the PC."
    }

    fun open() = launch {
        if (!opened) {
            val saved = client.read(row)
            opened = true
            if (saved != null) {
                update(saved)
                // The last write may precede an interrupt, an approval or a save on the PC.
                // Opening a transfer can reconcile its receipt but never send mesh bytes.
                if (saved.receipt?.canRestart != true || saved.receipt.state == "review") {
                    update(client.refresh(row, saved))
                }
                return@launch
            }
        }
        connections()
    }

    private suspend fun connections() {
        pc = null
        editor = null
        choices = emptyList()
        page = LinkPage.CONNECT
        val model = client.source(row)
        source = model
        choices = client.choices(row)
        plan = plan ?: job?.plan ?: LinkPlan(
            name = "Prop_" + row.id.take(8),
            heightCm = (model.info.height * 100).roundToInt().coerceIn(1, 10000)
        )
    }

    fun newPlan() = launch {
        proposal = null
        connections()
    }

    fun connect(target: LinkGateway) = launch {
        val result = client.status(row, target)
        pc = target
        editor = result
        page = LinkPage.PLAN
    }

    fun review() {
        if (busy || page != LinkPage.PLAN) return
        val model = source ?: return
        val current = plan ?: return
        val destination = editor ?: return
        val target = pc ?: return
        if (current.warning(destination) != null) return
        proposal = LinkTransfer(row.id, row.created, target, destination, current, model.sha256, model.bytes)
        error = null
        detail = null
        page = LinkPage.REVIEW
    }

    fun back(dismiss: () -> Unit) {
        if (busy) {
            dismiss()
            return
        }
        detail = null
        error = null
        when (page) {
            LinkPage.REVIEW -> {
                proposal = null
                page = LinkPage.PLAN
            }
            LinkPage.PLAN -> page = LinkPage.CONNECT
            LinkPage.CONNECT -> if (job == null) dismiss() else page = LinkPage.TRACK
            LinkPage.TRACK -> dismiss()
        }
    }

    private suspend fun update(value: LinkTransfer) = withContext(Dispatchers.Main.immediate) {
        val replaced = job?.id != value.id
        if (replaced || value.receipt?.before != true) before = null
        if (replaced || value.receipt?.after != true) after = null
        job = value
        page = LinkPage.TRACK
    }

    fun send() {
        val request = proposal ?: return
        if (page != LinkPage.REVIEW || request.plan != plan || request.editor != editor || request.gateway != pc) return
        launch {
            progress = true
            client.send(row, request, job?.id, ::update)
        }
    }

    fun resume() = launch {
        progress = true
        client.resume(row, requireNotNull(job), ::update)
    }

    fun refresh(cancel: Boolean = false) = launch {
        update(client.refresh(row, requireNotNull(job), cancel))
    }

    fun compare() = launch {
        val current = requireNotNull(job)
        val receipt = requireNotNull(current.receipt)
        if (receipt.after && after == null) after = preview(current, "after")
        if (receipt.before && before == null) before = preview(current, "before")
    }

    private suspend fun preview(current: LinkTransfer, name: String) = withContext(Dispatchers.IO) {
        val data = client.frame(row, current, name, false)
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, options)
        options.inJustDecodeBounds = false
        options.inSampleSize = 1
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 1280) options.inSampleSize *= 2
        requireNotNull(BitmapFactory.decodeByteArray(data, 0, data.size, options)).asImageBitmap()
    }

    fun attach(frame: String, show: (String) -> Unit) = launch {
        val current = requireNotNull(job)
        client.frame(row, current, frame, true)
        show(frameId(current, frame))
    }
}
