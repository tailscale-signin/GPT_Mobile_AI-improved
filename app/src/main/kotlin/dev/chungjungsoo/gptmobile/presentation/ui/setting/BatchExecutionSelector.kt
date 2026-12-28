package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.openrouter.BatchExecution
import dev.chungjungsoo.gptmobile.presentation.common.BatchPrivacyControl

@Composable
internal fun BatchExecutionSelector(execution: BatchExecution, enabled: Boolean, select: (BatchExecution) -> Unit) {
    Column(Modifier.fillMaxWidth().selectableGroup()) {
        BatchExecution.entries.forEach { option ->
            val selected = execution == option
            val privateJob = option == BatchExecution.PRIVATE
            Row(
                Modifier.fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .testTag(if (privateJob) "batch_private" else "batch_discounted")
                    .selectable(selected, enabled, Role.RadioButton) { select(option) },
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(selected, onClick = null, enabled = enabled, modifier = Modifier.padding(end = 12.dp))
                Column(Modifier.padding(vertical = 6.dp)) {
                    Text(option.title, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (privateJob) {
                            "Standard rates · Requests zero data retention. OpenRouter account rules apply."
                        } else {
                            "Batch rates · OpenRouter may store prompts and results for 30 days."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
    BatchPrivacyControl()
}
