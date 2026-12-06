package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState
import dev.chungjungsoo.gptmobile.data.research.ResearchExecutionRecord
import dev.chungjungsoo.gptmobile.data.research.ResearchNextAction

/** Renders the durable attempt before a source session or a provider request exists. */
@Composable
internal fun ResearchAttemptProgressCard(
    execution: ResearchExecutionRecord,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    onReviewInterruptedRequests: () -> Unit,
    debugMode: Boolean = false,
    profileStatistics: List<dev.chungjungsoo.gptmobile.data.research.ResearchProfileStatistics> = emptyList(),
    profileNames: Map<String, String> = emptyMap(),
    onReviewScope: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val attempt = execution.attempt
    val presentation = remember(execution) { researchProgressPresentation(execution) }
    val history = remember(execution) { researchActivityHistory(execution) }
    var expanded by rememberSaveable(execution.accepted.taskId, attempt.attemptId) { mutableStateOf(false) }
    val canRetry = (attempt.state.terminal && attempt.state != ResearchAttemptState.COMPLETED) || attempt.state == ResearchAttemptState.BLOCKED_CONFIGURATION
    val needsReconciliation = attempt.nextAction == ResearchNextAction.RECONCILE_REQUESTS
    Card(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TaskProgressHeading(presentation)
            if (attempt.state == ResearchAttemptState.WAITING_RESOURCE) {
                Text(
                    if (attempt.blockedReason?.contains("benchmark", ignoreCase = true) == true) "The saved attempt is waiting for the current benchmark trial to release its resource." else "The saved attempt is waiting for shared resources.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            if (needsReconciliation) Text("Earlier requests may have been accepted. Review the saved records before authorizing another attempt.", style = MaterialTheme.typography.bodySmall)
            if (needsReconciliation) {
                OutlinedButton(onClick = onReviewInterruptedRequests) { Text("Review interrupted requests") }
            }
            if (history.isNotEmpty()) {
                TextButton(onClick = { expanded = !expanded }, modifier = Modifier.testTag("research_activity_history")) {
                    Text(if (expanded) "Hide activity" else "Show activity · ${history.size} recorded stages")
                }
                if (expanded) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.testTag("research_activity_receipts")) {
                        history.forEach { receipt ->
                            Text(
                                researchAttemptTitle(receipt.state) + if (receipt.dispatched) " · request dispatched" else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
            if (debugMode) ResearchProfileStatisticsPanel(profileStatistics, profileNames)
            if (canRetry && !needsReconciliation && onReviewScope != null) {
                TextButton(onClick = onReviewScope, modifier = Modifier.testTag("research_review_scope")) { Text("Narrow research questions") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!attempt.state.terminal) OutlinedButton(onClick = onStop) { Text("Stop") }
                if (canRetry) {
                    OutlinedButton(onClick = onRetry, enabled = !needsReconciliation) {
                        Text(if (attempt.nextAction == ResearchNextAction.RETRY_DELIVERY) "Retry writing" else "Retry research")
                    }
                }
            }
        }
    }
}
