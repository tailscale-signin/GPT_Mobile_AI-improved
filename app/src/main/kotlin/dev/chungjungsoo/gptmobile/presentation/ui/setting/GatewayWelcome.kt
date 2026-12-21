package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp

@Composable
internal fun GatewayWelcome(onDismiss: () -> Unit) {
    val prefs = LocalContext.current.getSharedPreferences("gateway_welcome", 0)
    var setup by rememberSaveable { mutableStateOf(prefs.getBoolean("seen", false)) }
    if (setup) {
        GatewayControlSettingsDialog(onDismiss = onDismiss)
        return
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Meet Gateway") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier.fillMaxWidth().background(
                    Brush.linearGradient(listOf(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.tertiaryContainer)),
                    RoundedCornerShape(24.dp)
                ).padding(24.dp)
            ) {
                Icon(
                    Icons.Rounded.Computer,
                    contentDescription = null,
                    modifier = Modifier.size(48.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
            Text("Connect GPT Mobile to your Windows computer for remote AI and workspace tools.")
            Text("1. Open Gateway on your Windows computer.")
            Text("2. Create a pairing invitation in Gateway.")
            Text("3. Open the invitation on this phone and approve the connection.")
            Text(
                "Your saved profiles can use the connected computer when it is available.",
                style = MaterialTheme.typography.bodySmall
            )
        }
    }, confirmButton = {
        Button(onClick = {
            prefs.edit().putBoolean("seen", true).apply()
            setup = true
        }) { Text("Set up Gateway") }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text("Later") } })
}
