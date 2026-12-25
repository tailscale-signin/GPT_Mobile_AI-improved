package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.github.GitHubChatDecision
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog
import java.text.DateFormat
import java.util.Date

/** A transcript receipt owns its original question, never a pending execution callback. */
@Composable
internal fun GitHubChoiceReceipt(decision: GitHubChatDecision, modifier: Modifier = Modifier) {
    var showDetails by rememberSaveable(decision.id, decision.expectedHeadSha, decision.conversationIdentity) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val stoppedWithoutChoice = decision.cancelled && decision.answer == "Stop this task. Do not implement the proposed choice."
    val label = if (stoppedWithoutChoice) "Task stopped" else "Choice saved"
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClickLabel = "View saved choice") { showDetails = true }
            .testTag("github_choice_receipt_${decision.id}"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(if (stoppedWithoutChoice) Icons.Rounded.Close else Icons.Rounded.Check, null, Modifier.size(18.dp), tint = colors.primary)
        if (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.3f) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = colors.primary)
                Text(decision.answer.orEmpty(), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        } else {
            Text(label, style = MaterialTheme.typography.labelMedium, color = colors.primary)
            Text(decision.answer.orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Rounded.ChevronRight, null, Modifier.size(16.dp), tint = colors.primary)
    }
    if (showDetails) {
        FadingAlertDialog(
            onDismissRequest = { showDetails = false },
            title = { Text(label) },
            text = {
                SelectionContainer {
                    Column(
                        Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(rememberScrollState()).testTag("github_choice_details_${decision.id}"),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(decision.question, style = MaterialTheme.typography.titleSmall)
                        if (decision.context.isNotBlank()) Text(decision.context, style = MaterialTheme.typography.bodyMedium)
                        decision.options.forEachIndexed { index, option ->
                            val selected = decision.selectedOption == index
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (selected) Icon(Icons.Rounded.Check, "Selected", Modifier.size(18.dp), tint = colors.primary)
                                Column(Modifier.weight(1f)) {
                                    Text(option.label, color = if (selected) colors.primary else colors.onSurface, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
                                    if (option.detail.isNotBlank()) Text(option.detail, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                                }
                            }
                        }
                        if (decision.selectedOption == null) {
                            Text(if (stoppedWithoutChoice) "Saved instruction" else "Your answer", style = MaterialTheme.typography.labelMedium, color = colors.primary)
                            Text(decision.answer.orEmpty(), fontWeight = FontWeight.Bold)
                        }
                        if (decision.automatic) Text("Suggested option selected automatically", style = MaterialTheme.typography.bodySmall)
                        decision.answeredAtMillis?.let { Text("Saved ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it))}", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
                        decision.expectedHeadSha?.let { Text("Source revision ${it.take(12)}", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
                        Text("This records your saved answer. Task progress is shown in the conversation.", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showDetails = false }) { Text("Close") } }
        )
    }
}
