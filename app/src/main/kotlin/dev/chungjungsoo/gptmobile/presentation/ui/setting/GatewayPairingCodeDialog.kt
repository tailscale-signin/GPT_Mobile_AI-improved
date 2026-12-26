package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayPairingCode
import kotlinx.coroutines.delay

@Composable
internal fun GatewayPairingCodeDialog(prompt: GatewayCodePrompt, busy: Boolean, error: String?, dismiss: () -> Unit, submit: (String) -> Unit) {
    // Never put a code in a saved instance state, navigation argument or profile.
    var input by remember(prompt) { mutableStateOf("") }
    var reveal by remember(prompt) { mutableStateOf(false) }
    var expired by remember(prompt) { mutableStateOf(false) }
    val focus = remember(prompt) { FocusRequester() }
    LaunchedEffect(prompt) {
        delay((prompt.offer.expiresAt * 1_000L - System.currentTimeMillis()).coerceAtLeast(0L))
        expired = true
        input = ""
    }
    val code = gatewayPairingCode(input)
    val invalid = input.length >= 4 && code == null
    fun pair() {
        if (busy || expired || code == null) return
        input = ""
        reveal = false
        submit(code)
    }
    Dialog(
        onDismissRequest = { if (!busy) dismiss() },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn, usePlatformDefaultWidth = false)
    ) {
        Surface(Modifier.widthIn(max = 440.dp).fillMaxWidth(.92f), shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Pair with your PC", style = MaterialTheme.typography.headlineSmall)
                Text(prompt.profile.name.take(80), style = MaterialTheme.typography.titleMedium)
                Text("In Windows Gateway, select Devices, then Show pairing code. Enter the four characters here.")
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it.trim().take(5) },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("gateway_pairing_code"),
                    label = { Text("Pairing code") },
                    singleLine = true,
                    enabled = !busy && !expired,
                    isError = invalid || expired || error != null && input.isEmpty(),
                    textStyle = MaterialTheme.typography.headlineSmall.copy(fontFamily = FontFamily.Monospace, letterSpacing = 5.sp),
                    visualTransformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { pair() }),
                    trailingIcon = {
                        TextButton(onClick = { reveal = !reveal }, enabled = !busy && !expired) { Text(if (reveal) "Hide" else "Show") }
                    }
                )
                // Request focus from the dialog composition, once the field is attached.
                LaunchedEffect(prompt, busy, expired) {
                    if (!busy && !expired) focus.requestFocus()
                }
                val message = when {
                    expired -> "This request expired. Close it and select your PC again."
                    invalid -> "Use four letters or numbers. Codes never contain I, O, 0 or 1."
                    input.isEmpty() -> error
                    else -> null
                }
                if (message != null) Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = dismiss, enabled = !busy) { Text(if (expired) "Close" else "Cancel") }
                    Button(onClick = { pair() }, enabled = code != null && !expired && !busy, modifier = Modifier.testTag("gateway_pairing_submit")) {
                        Text(if (busy) "Pairing…" else "Pair")
                    }
                }
            }
        }
    }
}
