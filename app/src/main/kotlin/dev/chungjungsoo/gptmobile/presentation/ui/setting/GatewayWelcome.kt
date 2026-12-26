package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
internal fun GatewayWelcome(onDismiss: () -> Unit) {
    val prefs = LocalContext.current.getSharedPreferences("gateway_welcome", 0)
    var setup by rememberSaveable { mutableStateOf(prefs.getBoolean("seen", false)) }
    if (setup) {
        GatewayControlSettingsDialog(onDismiss = onDismiss)
        return
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxWidth(.94f).fillMaxHeight(.92f),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Column(
                        Modifier.fillMaxWidth().background(
                            Brush.linearGradient(listOf(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.tertiaryContainer)),
                            RoundedCornerShape(24.dp)
                        ).padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Rounded.Computer, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
                        Text("Meet Gateway", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        Text("Use your Windows PC from Nexus AI.", color = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                    GatewayIntroSection("What you can do", "Run AI on your PC, install plugin packs and continue chats from your phone.")
                    GatewayWindowsInstaller()
                    GatewayIntroSection("1 · Find your PC", "Use the same private Wi-Fi. In Windows Gateway, select Devices, then Show pairing code.")
                    GatewayIntroSection("2 · Enter the code", "Select your PC on this phone and enter the four characters shown on the PC.")
                    GatewayIntroSection("3 · Approve once", "Compare the groups on both screens and choose Allow on the PC. Nexus AI remembers this connection.")
                }
                Button(
                    onClick = {
                        prefs.edit().putBoolean("seen", true).apply()
                        setup = true
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Set up Gateway") }
                TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("Later") }
            }
        }
    }
}

@Composable
private fun GatewayIntroSection(title: String, description: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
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
