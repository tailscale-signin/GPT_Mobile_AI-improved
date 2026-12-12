package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.research.ResearchPlanReview

/** Edits a reviewed question subset; the existing retry owner dispatches subsequent work. */
@Composable
internal fun ResearchPlanScopeDialog(
    review: ResearchPlanReview,
    saving: Boolean,
    onDismiss: () -> Unit,
    onSave: (Set<String>) -> Unit
) {
    val all = remember(review) { review.plan.questions.map { it.id }.toSet() }
    var retained by remember(review) { mutableStateOf(all) }
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text("Narrow research questions") },
        text = {
            Column(
                Modifier.heightIn(max = LocalConfiguration.current.screenHeightDp.dp * 0.6f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Choose the questions to keep. Existing sources and notes stay with this task. The saved scope applies when you retry research.")
                review.plan.questions.forEach { question ->
                    val checked = question.id in retained
                    Row(
                        Modifier.fillMaxWidth().toggleable(
                            value = checked,
                            enabled = !saving,
                            role = Role.Checkbox,
                            onValueChange = { retained = if (it) retained + question.id else retained - question.id }
                        ).padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(checked = checked, onCheckedChange = null, enabled = !saving)
                        Text(question.text, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Text("${retained.size} of ${all.size} questions selected. Keep at least one question.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(retained) },
                enabled = !saving && retained.isNotEmpty() && retained != all,
                modifier = Modifier.testTag("research_save_scope")
            ) { Text(if (saving) "Saving…" else "Save scope") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !saving) { Text("Cancel") } }
    )
}
