package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPreference
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode

@Composable
internal fun ProfileReasoningPreferenceControl(
    preference: ProfileReasoningPreference,
    enabled: Boolean,
    onModeChanged: (ReasoningMode) -> Unit,
    llama: Boolean = false
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text("Reasoning", style = MaterialTheme.typography.titleMedium)
        ReasoningMode.entries.forEach { mode ->
            Row(
                Modifier.fillMaxWidth().selectable(
                    selected = preference.mode == mode,
                    enabled = enabled,
                    role = Role.RadioButton,
                    onClick = { onModeChanged(mode) }
                ).padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(selected = preference.mode == mode, onClick = null, enabled = enabled)
                Text(if (llama && mode == ReasoningMode.AUTO) "Auto" else ProfileReasoningPreference(mode).title, Modifier.padding(start = 8.dp))
            }
        }
        val explanation = when {
            llama && preference.mode == ReasoningMode.AUTO -> "Let the app and model template decide when to think."
            llama && preference.mode == ReasoningMode.ON -> "Request reasoning on every eligible turn."
            else -> preference.explanation
        }
        Text(explanation, style = MaterialTheme.typography.bodySmall)
    }
}
