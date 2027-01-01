package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp

@Composable
internal fun GatewayWelcome(configured: Boolean = false, onDismiss: () -> Unit) {
    var setup by rememberSaveable { mutableStateOf(false) }
    if (configured || setup) {
        GatewayControlSettingsDialog(onDismiss = onDismiss)
        return
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Welcome to Gateway") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Use your Windows PC to run models from your phone.")
                GatewayWindowsInstaller()
                Text("Start Gateway on your PC. Keep both devices on the same trusted network.")
                Text("Enable Open Network mode on the PC, then select its address in Gateway settings. No key or pairing is needed for shared access.")
            }
        },
        confirmButton = { TextButton(onClick = { setup = true }) { Text("Set up Gateway") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Later") } }
    )
}

// A Gateway release is separate from the latest Android release. Never guess a
// download URL or send a Windows executable to the Android package installer.
private const val GATEWAY_WINDOWS_RELEASES = "https://github.com/tailscale-signin/GPT_Mobile_AI-improved/releases?q=Gateway"

@Composable
internal fun GatewayWindowsInstaller() {
    val handler = LocalUriHandler.current
    var unavailable by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("On Windows, open the newest Gateway release and run the x64 setup file.", style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { unavailable = runCatching { handler.openUri(GATEWAY_WINDOWS_RELEASES) }.isFailure }) {
            Text("Get Gateway for Windows")
        }
        if (unavailable) {
            Text("Copy this link and open it on your PC.", style = MaterialTheme.typography.bodySmall)
            SelectionContainer { Text(GATEWAY_WINDOWS_RELEASES, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
