package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.ToolResultCheckpoint
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent

/** The execution receipt survives a display excerpt being clipped by the task's output budget. */
internal fun ToolEvent.retrievalProgressPresentation(displayResult: String?): RetrievalProgressPresentation? =
    retrievalProgressPresentation(toolName, modelToolName, displayResult, ToolResultCheckpoint.execution(this))

@Composable
internal fun RetrievalProgressCard(presentation: RetrievalProgressPresentation, modifier: Modifier = Modifier, expanded: Boolean = true) {
    Surface(
        modifier = modifier.fillMaxWidth().testTag("retrieval_progress_receipt"),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(presentation.heading, style = MaterialTheme.typography.labelLarge)
            presentation.status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            Text(presentation.acquisition, style = MaterialTheme.typography.bodySmall)
            presentation.sourceCoverage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            Text(presentation.verification, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (expanded) {
                Text(presentation.inference, style = MaterialTheme.typography.bodySmall)
                presentation.measurementNote?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
                Text(presentation.cloud, style = MaterialTheme.typography.bodySmall)
                presentation.costScope?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
            }
        }
    }
}
