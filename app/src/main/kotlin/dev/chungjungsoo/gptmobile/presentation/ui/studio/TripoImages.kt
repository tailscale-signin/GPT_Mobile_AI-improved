package dev.chungjungsoo.gptmobile.presentation.ui.studio

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshDraft
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshReview
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshSession
import dev.chungjungsoo.gptmobile.studio.StudioImage
import dev.chungjungsoo.gptmobile.studio.StudioJob
import dev.chungjungsoo.gptmobile.studio.StudioStage
import dev.chungjungsoo.gptmobile.studio.mesh.MeshInput

/** Only completed outputs from the active public Image Studio journal are eligible. */
internal fun tripoImages(jobs: List<StudioJob>): List<StudioImage> = jobs.asSequence()
    .filter { it.stage == StudioStage.COMPLETE }
    .flatMap { job ->
        job.images.asSequence().filter {
            it.jobId == job.id && it.roomId == job.roomId && it.path.isNotBlank() && it.id.isNotBlank()
        }
    }.distinctBy { it.id }.distinctBy { it.path }.toList()

internal fun tripoDraft(chosen: List<StudioImage>, current: List<StudioImage>): MeshDraft? {
    if (chosen.size !in 1..4 || chosen.distinctBy { it.path }.size != chosen.size || chosen.distinctBy { it.id }.size != chosen.size) return null
    val photos = chosen.map { image ->
        val live = current.singleOrNull {
            it.id == image.id && it.jobId == image.jobId && it.roomId == image.roomId && it.path == image.path
        } ?: return null
        MeshInput(path = live.path)
    }
    return MeshDraft(photos = photos)
}

internal class TripoImages(val images: List<StudioImage>, val review: (List<StudioImage>) -> Unit)

internal val LocalTripoImages = staticCompositionLocalOf<TripoImages?> { null }

@Composable
internal fun rememberTripoImages(studio: StudioSession, mesh: MeshSession, jobs: List<StudioJob>, available: Boolean): TripoImages? {
    if (!available || !mesh.tripoAvailable || studio.submitting || !studio.publicLibrary) return null
    return remember(studio, mesh, jobs) {
        TripoImages(tripoImages(jobs)) { selection ->
            if (mesh.tripoAvailable && !mesh.busy && !mesh.visible && !studio.submitting && studio.publicLibrary) {
                val draft = tripoDraft(selection, tripoImages(studio.jobs.value))
                if (draft == null) {
                    studio.error = "A selected image changed. Choose the views again."
                } else {
                    studio.dismiss()
                    mesh.review(draft, MeshReview.TRIPO)
                }
            }
        }
    }
}

@Composable
internal fun TripoSelectionBar(selected: List<StudioImage>, review: () -> Unit, cancel: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(18.dp)).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text("Select up to four views of one object, front first.", style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = review, enabled = selected.isNotEmpty(), modifier = Modifier.weight(1f).testTag("tripo.review")) {
                Text("Review in Tripo · ${selected.size}/4")
            }
            TextButton(onClick = cancel) { Text("Cancel") }
        }
    }
}
