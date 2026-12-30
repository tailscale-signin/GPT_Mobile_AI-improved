package dev.chungjungsoo.gptmobile.presentation.ui.studio

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.studio.StudioImage
import dev.chungjungsoo.gptmobile.studio.StudioJob

/** Compare only actual results of this job. No extra requests or inferred aesthetic scores. */
@Composable
internal fun StudioCandidateComparison(
    job: StudioJob,
    privateMode: Boolean,
    onOpen: (StudioImage) -> Unit,
    onUpdate: (StudioImage) -> Unit,
    onDismiss: () -> Unit
) {
    val colours = MaterialTheme.colorScheme
    val candidates = job.images.distinctBy { it.id }.take(4)
    StudioPanel("Compare images", onDismiss, privateMode) {
        Text(
            "${candidates.size} of ${job.request.count} requested images returned. Choose your favourite visually.",
            style = MaterialTheme.typography.bodySmall,
            color = colours.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 12.dp)
        )
        candidates.chunked(2).forEachIndexed { rowIndex, row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEachIndexed { index, image ->
                    key(image.id) {
                        val ordinal = rowIndex * 2 + index + 1
                        Column(Modifier.weight(1f).padding(bottom = 12.dp)) {
                            StudioPreview(
                                image.path,
                                "Candidate $ordinal",
                                Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(12.dp))
                                    .background(colours.surfaceVariant)
                                    .testTag("studio.candidate.$ordinal")
                                    .clickable(role = Role.Button) {
                                        onDismiss()
                                        onOpen(image)
                                    },
                                edge = 512
                            )
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("Candidate $ordinal", style = MaterialTheme.typography.labelLarge)
                                    Text("${image.width} × ${image.height}", style = MaterialTheme.typography.bodySmall)
                                }
                                StudioFavourite(image, onUpdate = onUpdate)
                            }
                        }
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        Text(
            "Dimensions are verified from saved images. Visual quality is for you to judge; no extra generation is performed.",
            color = colours.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall
        )
    }
}
