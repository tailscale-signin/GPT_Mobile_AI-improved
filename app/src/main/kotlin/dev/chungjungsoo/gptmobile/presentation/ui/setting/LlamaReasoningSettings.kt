package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.context.LlamaReasoningOptions
import dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPreference
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog
import dev.chungjungsoo.gptmobile.presentation.common.SettingItem

internal const val LLAMA_REASONING_TITLE = "Llama reasoning options"

private val efforts = mapOf(
    null to "Server default",
    "slider" to "Follow Instant–Pro",
    "minimal" to "Minimal",
    "low" to "Low",
    "medium" to "Medium",
    "high" to "High",
    "xhigh" to "Extra high",
    "max" to "Maximum"
)
private val preservation = mapOf(null to "Server default", true to "Preserve", false to "Do not preserve")

@Composable
internal fun LlamaReasoningSettings(
    preference: ProfileReasoningPreference,
    enabled: Boolean,
    onSave: (LlamaReasoningOptions?) -> Unit
) {
    val saved = preference.llama
    var editing by remember { mutableStateOf(false) }
    val budget = when (val limit = saved?.budgetTokens) {
        null -> if (saved?.effort == "slider") "Adaptive budget" else "Default budget"
        -1 -> "Server budget"
        0 -> "Skip thinking"
        else -> "$limit tokens"
    }
    SettingItem(
        title = LLAMA_REASONING_TITLE,
        description = if (saved == null) "Effort, thinking budget and history" else "${efforts[saved.effort] ?: "Custom"} · $budget",
        enabled = enabled,
        onItemClick = { editing = true },
        showTrailingIcon = true,
        showLeadingIcon = false
    )
    if (!editing || !enabled) return

    var effort by remember(saved) { mutableStateOf(saved?.effort) }
    var tokens by remember(saved) { mutableStateOf(saved?.budgetTokens?.toString().orEmpty()) }
    var message by remember(saved) { mutableStateOf(saved?.budgetMessage.orEmpty()) }
    var preserve by remember(saved) { mutableStateOf(saved?.preserve) }
    val options = LlamaReasoningOptions(effort, tokens.toIntOrNull(), message.takeIf { it.isNotBlank() }, preserve)
    val badBudget = tokens.isNotEmpty() && options.budgetTokens !in -1..16_777_216
    val badMessage = !LlamaReasoningOptions(budgetMessage = options.budgetMessage).isValid()
    FadingAlertDialog(
        title = { Text("Llama reasoning") },
        onDismissRequest = { editing = false },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (preference.mode == ReasoningMode.OFF) {
                    Text("Thinking is off. These settings apply when reasoning is allowed.", style = MaterialTheme.typography.bodySmall)
                }
                OptionMenu("Reasoning effort", efforts, effort) { effort = it }
                OutlinedTextField(
                    modifier = Modifier.fillMaxWidth(),
                    value = tokens,
                    onValueChange = { tokens = it.trim() },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Next),
                    label = { Text("Thinking budget in tokens") },
                    placeholder = { Text(if (effort == "slider") "Adaptive" else "Server default") },
                    isError = badBudget,
                    supportingText = {
                        Text(
                            when {
                                badBudget -> "Use a whole number from −1 to 16,777,216."
                                effort == "slider" && tokens.isEmpty() -> "The budget scales with Instant–Pro. Enter a limit or use −1 for the server budget."
                                else -> "Use 0 to end thinking immediately or −1 for the server budget. Positive limits leave room for the answer."
                            }
                        )
                    }
                )
                OutlinedTextField(
                    modifier = Modifier.fillMaxWidth(),
                    value = message,
                    onValueChange = { message = it },
                    singleLine = true,
                    label = { Text("Budget message") },
                    placeholder = { Text("Give the final answer now.") },
                    isError = badMessage,
                    supportingText = {
                        Text(if (badMessage) "Use one line of up to 512 printable characters." else "Optional guidance when the thinking budget runs out. ${message.length}/512")
                    }
                )
                OptionMenu("Reasoning history", preservation, preserve) { preserve = it }
                Text(
                    "In a regular saved chat, Preserve can send this profile’s earlier reasoning from the same chat to a compatible model. It does not save new reasoning traces.",
                    style = MaterialTheme.typography.bodySmall
                )
                TextButton(onClick = {
                    effort = null
                    tokens = ""
                    message = ""
                    preserve = null
                }) { Text("Restore server defaults") }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !badBudget && options.isValid(),
                onClick = {
                    onSave(options.takeUnless { it == LlamaReasoningOptions() })
                    editing = false
                }
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = { editing = false }) { Text(stringResource(R.string.cancel)) }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> OptionMenu(label: String, choices: Map<T, String>, selected: T, onSelect: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, true).fillMaxWidth(),
            value = choices[selected] ?: "Select an option",
            readOnly = true,
            onValueChange = {},
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) }
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            choices.forEach { (value, title) ->
                DropdownMenuItem(text = { Text(title) }, onClick = {
                    onSelect(value)
                    expanded = false
                })
            }
        }
    }
}
