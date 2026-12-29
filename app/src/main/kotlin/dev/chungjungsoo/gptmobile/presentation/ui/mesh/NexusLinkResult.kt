package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import dev.chungjungsoo.gptmobile.studio.mesh.LinkReceipt
import dev.chungjungsoo.gptmobile.studio.mesh.LinkTransfer
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

@Composable
internal fun LinkComparison(before: ImageBitmap?, after: ImageBitmap?) {
    val preview = after ?: before
    var split by remember { mutableFloatStateOf(.5f) }
    if (preview != null) {
        val both = before != null && after != null && before.width == after.width && before.height == after.height
        val scrub = if (both) {
            Modifier.testTag("mesh.link.comparison")
                .pointerInput(before, after) {
                    detectHorizontalDragGestures { change, _ ->
                        change.consume()
                        split = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    }
                }.pointerInput(before, after) {
                    detectTapGestures(
                        onTap = { split = (it.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f) },
                        onDoubleTap = { split = .5f }
                    )
                }
        } else {
            Modifier
        }
        Box(Modifier.fillMaxWidth().aspectRatio((preview.width.toFloat() / preview.height).coerceIn(.5f, 2.4f)).clip(RoundedCornerShape(16.dp)).then(scrub)) {
            Image(preview, if (after != null) "After placement" else "Before placement", Modifier.fillMaxSize())
            if (both) {
                Image(
                    before,
                    "Before placement",
                    Modifier.fillMaxSize().drawWithContent {
                        val edge = split * size.width
                        clipRect(right = edge) { this@drawWithContent.drawContent() }
                        drawLine(Color.Black.copy(alpha = .52f), Offset(edge, 0f), Offset(edge, size.height), 4.dp.toPx())
                        drawLine(Color.White, Offset(edge, 0f), Offset(edge, size.height), 2.dp.toPx())
                        drawCircle(Color.Black.copy(alpha = .6f), 12.dp.toPx(), Offset(edge, size.height / 2))
                        drawCircle(Color.White, 7.dp.toPx(), Offset(edge, size.height / 2))
                    }
                )
            }
        }
        if (both) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                LinkTitle("Before")
                Text("${(split * 100).roundToInt()}%", style = MaterialTheme.typography.labelMedium)
                LinkTitle("After")
            }
            Slider(
                value = split,
                onValueChange = { split = it },
                modifier = Modifier.testTag("mesh.link.split").semantics {
                    contentDescription = "Before and after split"
                    stateDescription = "${(split * 100).roundToInt()}% before"
                }
            )
        } else if (before != null && after != null) {
            LinkNote("Viewport size changed. Showing the two frames separately.")
            Image(before, "Before placement", Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun LinkFrames(state: NexusLinkPresenter, receipt: LinkReceipt, show: (String) -> Unit) {
    val before = state.before.takeIf { receipt.before }
    val after = state.after.takeIf { receipt.after }
    LinkComparison(before, after)
    if (receipt.before && before == null || receipt.after && after == null) {
        OutlinedButton(onClick = state::compare, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
            Text(if (receipt.before && receipt.after) "Compare viewport frames" else "Preview viewport frame")
        }
    }
    if (receipt.after) {
        LinkMainAction("Bring frame to Studio", Icons.Rounded.PhotoCamera, !state.busy, "mesh.link.after") {
            state.attach("after", show)
        }
    }
    if (receipt.before) TextButton(onClick = { state.attach("before", show) }, enabled = !state.busy) { Text("Bring before frame to Studio") }
    LinkNote("Saved frames appear under Related versions on this device.")
}

@Composable
private fun LinkTracking(state: NexusLinkPresenter, job: LinkTransfer) {
    val receipt = job.receipt
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    var polls by remember(job.id) { mutableIntStateOf(0) }
    LaunchedEffect(receipt?.state, state.busy, state.error, lifecycle, polls) {
        if (lifecycle.isAtLeast(Lifecycle.State.STARTED) && !state.busy && state.error == null && receipt?.waiting == true && polls < 60) {
            delay(3000)
            polls++
            state.refresh()
        }
    }
    if (state.progress || receipt?.state == "uploading") {
        val offset = receipt?.offset ?: 0
        val fraction = offset.toFloat() / job.bytes
        val label = when {
            state.progress && fraction >= 1f -> "Checking handoff…"
            state.progress -> "Transferring"
            fraction >= 1f -> "Uploaded · confirm status to continue"
            else -> "Transfer paused"
        }
        LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
        Text("$label · ${(100 * fraction).toInt()}%")
        Text("$offset / ${job.bytes} bytes acknowledged", style = MaterialTheme.typography.bodySmall)
    }
    if (state.progress) {
        TextButton(onClick = state::pause) { Text("Pause transfer") }
    } else {
        if (receipt?.state == "pending") {
            LinkNote("Review this transfer in the Nexus Link panel on ${job.gateway.label}. Confirm the level and selection before approving.")
        }
        if (receipt == null) {
            LinkNote("The PC has not confirmed this transfer. Retry checks this ID first and sends the reviewed model only if needed.", warning = true)
            LinkMainAction("Retry transfer", Icons.Rounded.Refresh, !state.busy, "mesh.link.retry", state::resume)
        } else if (receipt.state == "unknown") {
            LinkNote("Handoff unconfirmed. Check this ID on your PC and refresh before starting another transfer.", warning = true)
        }
        if (polls >= 60 && receipt?.waiting == true) LinkNote("Automatic checks paused. Refresh when the PC is ready.")
        if (receipt?.state == "uploading") {
            LinkMainAction("Resume transfer", Icons.Rounded.Refresh, !state.busy, "mesh.link.resume", state::resume)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(enabled = !state.busy, onClick = { state.refresh() }) { Text("Refresh status") }
            if (receipt?.canCancel == true) {
                TextButton(enabled = !state.busy, onClick = { state.refresh(cancel = true) }) { Text("Cancel request") }
            }
        }
    }
    LinkSummary(job)
}

@Composable
internal fun LinkResult(state: NexusLinkPresenter, dismiss: () -> Unit, show: (String) -> Unit) {
    val job = state.job ?: return
    val receipt = job.receipt
    val complete = receipt?.complete == true
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(job.plan.name, Modifier.weight(1f), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
        LinkStatus(receipt?.state?.replaceFirstChar { it.titlecase() } ?: if (state.progress) "Sending" else "Unconfirmed")
    }
    if (receipt != null && receipt.message.isNotBlank()) LinkNote(receipt.message)
    state.detail?.let { LinkNote(it) }
    if (complete) {
        LinkPanel {
            LinkPair("Project", "${job.editor.project} · ${job.editor.level}")
            LinkPair("Build target", job.plan.target.uppercase())
            LinkPair("PC save", if (receipt.saved) "Saved" else "Unsaved")
            LinkTitle("Editor report")
            Text(receipt.report.ifBlank { "No metrics reported by this editor." }, style = MaterialTheme.typography.bodyMedium)
        }
        if (!receipt.saved) LinkNote("Review this version on the PC. Save or undo there, then refresh this receipt.")
        if (receipt.before || receipt.after) LinkFrames(state, receipt, show)
        if (job.plan.capture && !receipt.before && !receipt.after) LinkNote("The editor has no viewport frames. Check its capture settings and refresh.")
        TextButton(enabled = !state.busy, onClick = { state.refresh() }) { Text("Refresh receipt") }
    } else {
        if (!receipt?.report.isNullOrBlank()) LinkNote(receipt.report)
        LinkTracking(state, job)
    }
    LinkTitle("Transfer ID")
    Text(job.id, style = MaterialTheme.typography.bodySmall)
    if (receipt?.canRestart == true || !state.progress && (state.error != null || receipt == null || receipt.state == "unknown")) {
        var confirm by remember(job.id) { mutableStateOf(false) }
        if (confirm) LinkNote("Check the PC for pending changes first. Sending a new plan replaces this device’s tracking record. It does not cancel an earlier request.", warning = true)
        TextButton(enabled = !state.busy, onClick = { if (confirm) state.newPlan() else confirm = true }) {
            Text(if (confirm) "Start a separate transfer" else "New plan")
        }
    }
    TextButton(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp), onClick = dismiss) { Text("Back to 3D Studio") }
}
