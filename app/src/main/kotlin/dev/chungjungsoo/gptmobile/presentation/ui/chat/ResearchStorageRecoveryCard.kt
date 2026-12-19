package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.research.ResearchStorageProblem

/** Recovery status has no retry or reset action that could overwrite an unreadable record. */
@Composable
internal fun ResearchStorageRecoveryCard(problems: List<ResearchStorageProblem>) {
    if (problems.isEmpty()) return
    val newer = problems.filter { it.code == "RESEARCH_SCHEMA_UPGRADE_REQUIRED" }
    val unassigned = problems.any { it.chatId == null }
    var details by remember(problems) { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (newer.isNotEmpty()) "Saved research needs a newer app" else "Saved research needs recovery", style = MaterialTheme.typography.titleSmall)
            Text("Retained recovery records: ${problems.size}", style = MaterialTheme.typography.bodySmall)
            if (unassigned) {
                Text("The conversation for these records could not be identified.", style = MaterialTheme.typography.bodySmall)
            }
            Text(
                when {
                    newer.isNotEmpty() && unassigned -> "The original records are preserved. Use an app version that supports their format to review the retained research."
                    newer.isNotEmpty() -> "The original records are preserved. Open this conversation with an app version that supports their format before continuing the affected research."
                    else -> "The original records are preserved. Review diagnostic recovery details before continuing the affected research."
                },
                style = MaterialTheme.typography.bodySmall
            )
            TextButton(onClick = { details = !details }) { Text(if (details) "Hide details" else "Show details") }
            if (details) {
                problems.take(16).forEach { problem ->
                    Text(
                        if (problem.observedSchemaVersion != null && problem.supportedSchemaVersion != null) "Saved format ${problem.observedSchemaVersion}; this app supports ${problem.supportedSchemaVersion}." else problem.code,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                if (problems.size > 16) Text("${problems.size - 16} more retained recovery records.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
