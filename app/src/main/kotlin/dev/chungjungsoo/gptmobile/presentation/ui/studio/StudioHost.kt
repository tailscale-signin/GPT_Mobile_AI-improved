package dev.chungjungsoo.gptmobile.presentation.ui.studio

import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.studio.StudioJob
import dev.chungjungsoo.gptmobile.studio.StudioOperation
import dev.chungjungsoo.gptmobile.studio.StudioRoute

@Composable
internal fun StudioEntry(home: Boolean) {
    val session = hiltViewModel<StudioSession>(key = if (home) "studio-home" else "studio-market")
    if (home) {
        IconButton(onClick = { session.show(StudioLaunch(library = true)) }, modifier = Modifier.testTag("images.home")) {
            Icon(Icons.Rounded.PhotoLibrary, "Images", tint = MaterialTheme.colorScheme.primary)
        }
    } else {
        OutlinedButton(onClick = { session.show(StudioLaunch()) }, modifier = Modifier.fillMaxWidth().testTag("images.market")) {
            Icon(Icons.Rounded.PhotoLibrary, null)
            Text("Open Image Studio", Modifier.padding(start = 8.dp))
        }
    }
    if (session.sheet != null) {
        LaunchedEffect(session) { session.bind(false) }
        val jobs by session.jobs.collectAsStateWithLifecycle()
        StudioHost(session, jobs)
    }
}

@Composable
internal fun StudioHost(
    session: StudioSession,
    jobs: List<StudioJob>,
    privateMode: Boolean = false,
    afterTurn: Int = 0,
    owner: (suspend () -> ChatRoomV2)? = null,
    onAttach: ((String) -> Unit)? = null,
    onText: ((String) -> Unit)? = null,
    accepted: (StudioLaunch, StudioJob) -> Unit = { _, _ -> }
) {
    val launch = session.sheet ?: return
    val images = remember(jobs) { jobs.flatMap { it.images } }
    val context = LocalContext.current
    val permission = "android.permission.ACCESS_LOCAL_NETWORK"
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) session.load(StudioRoute.GATEWAY) else session.error = "Allow local network access to use Windows Gateway."
    }
    val needsGrant = Build.VERSION.SDK_INT >= 37 && context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED
    key(launch, session.selectedJob) {
        StudioDialog(
            onDismiss = session::dismiss,
            images = images,
            models = session.models,
            loading = session.fetching || session.submitting,
            error = session.error,
            onLoad = { route ->
                if (!privateMode && route == StudioRoute.GATEWAY && needsGrant) ask.launch(permission) else session.load(route)
            },
            onAutoLoad = { session.load(if (needsGrant || privateMode) StudioRoute.DEVICE else null) },
            onSubmit = { session.submit(it, afterTurn, owner, accepted) },
            onUpdate = session::update,
            onDelete = { session.delete(it.jobId, it.id) },
            startInLibrary = launch.library,
            initialPrompt = launch.prompt,
            initialImageId = launch.imageId,
            initialReferences = launch.references,
            initialQuality = launch.quality,
            initialOperation = launch.operation,
            privateMode = privateMode,
            onUseInChat = onAttach?.let { attach -> { file -> session.attach(file, attach) } },
            onSendAsText = if (launch.composer && onText != null) {
                { text ->
                    session.dismiss()
                    onText(text)
                }
            } else {
                null
            },
            jobsContent = {
                val recent = jobs.filter { it.active || it.images.isEmpty() }
                if (recent.isNotEmpty()) {
                    Column(Modifier.fillMaxWidth().heightIn(max = 180.dp).verticalScroll(rememberScrollState())) {
                        recent.forEach { StudioCard(it, session, compact = true) }
                    }
                }
            }
        )
    }
}

@Composable
internal fun StudioCard(job: StudioJob, session: StudioSession, compact: Boolean = false) {
    val model = job.request.model
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).testTag("studio.render"),
        shape = MaterialTheme.shapes.large,
        color = colors.surfaceContainer
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(job.request.prompt, style = MaterialTheme.typography.bodyMedium, maxLines = if (compact) 1 else 5)
            Text("${model.route.title} · ${model.label}", color = colors.primary, style = MaterialTheme.typography.labelMedium, maxLines = 2)
            if (job.active) {
                job.preview?.takeUnless { compact }?.let { StudioPreview(it, "Rendering preview", Modifier.fillMaxWidth().height(180.dp)) }
                val pct = job.percent
                if (pct != null) LinearProgressIndicator(progress = { pct / 100f }, modifier = Modifier.fillMaxWidth()) else LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            if (job.images.isEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        listOfNotNull(job.status, job.percent?.takeIf { job.active }?.let { "$it%" }, job.eta?.takeIf { job.active }?.let { "About $it s" }).joinToString(" · "),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (job.active) {
                        TextButton(onClick = { session.stop(job.id) }) { Text(if (model.cloud) "Stop waiting" else "Cancel") }
                    } else {
                        TextButton(onClick = { session.delete(job.id) }) { Text("Dismiss") }
                    }
                }
            }
            job.images.forEach { image ->
                key(image.id) {
                    val detail = { session.show(StudioLaunch(library = true, imageId = image.id)) }
                    StudioPreview(
                        image.path,
                        image.request.prompt,
                        Modifier.fillMaxWidth().height((304f * image.height / image.width.coerceAtLeast(1)).coerceIn(170f, 388f).dp).clickable(onClickLabel = "Open image", onClick = detail),
                        edge = 1024
                    )
                    val receipt = image.receipt
                    Text(
                        listOfNotNull("${image.width} × ${image.height}", receipt.hardware.ifBlank { null }, receipt.durationMs?.let { "${it / 1000.0} s" }).joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant
                    )
                    Row {
                        TextButton(onClick = { session.show(StudioLaunch(imageId = image.id, operation = StudioOperation.EDIT, quality = job.request.quality)) }) { Text("Edit") }
                        TextButton(onClick = detail) { Text("View & save") }
                        TextButton(onClick = { session.update(image.copy(favourite = !image.favourite)) }) { Text(if (image.favourite) "Unfavourite" else "Favourite") }
                    }
                }
            }
        }
    }
}
