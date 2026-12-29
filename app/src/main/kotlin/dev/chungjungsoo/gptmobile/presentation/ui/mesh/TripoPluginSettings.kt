package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ViewInAr
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.studio.mesh.TRIPO_CREDITS
import dev.chungjungsoo.gptmobile.studio.mesh.TripoProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val tripoColors = darkColorScheme(
    primary = Color(0xFFFFD365),
    onPrimary = Color(0xFF251C08),
    primaryContainer = Color(0xFF423618),
    onPrimaryContainer = Color(0xFFFFE59F),
    secondary = Color(0xFFC4A7FF),
    secondaryContainer = Color(0xFF44335F),
    onSecondaryContainer = Color(0xFFF0E5FF),
    background = Color(0xFF121217),
    surface = Color(0xFF18181E),
    surfaceContainerLow = Color(0xFF202028),
    surfaceContainer = Color(0xFF262630),
    surfaceContainerHigh = Color(0xFF30303B),
    onSurface = Color(0xFFF6F4FA),
    onSurfaceVariant = Color(0xFFC8C5D1),
    outlineVariant = Color(0xFF44434F)
)

@Composable
internal fun TripoTheme(active: Boolean = true, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (active) tripoColors else MaterialTheme.colorScheme, content = content)
}

@Composable
internal fun TripoMark(subtitle: String, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(
            Icons.Rounded.ViewInAr,
            null,
            Modifier.size(42.dp).background(
                Brush.linearGradient(listOf(colors.primary, colors.secondary)),
                RoundedCornerShape(14.dp)
            ).padding(9.dp),
            tint = colors.onPrimary
        )
        Column(Modifier.weight(1f)) {
            Text("Tripo 3D", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(subtitle, color = colors.secondary, style = MaterialTheme.typography.labelMedium)
        }
    }
}

/** Local account management remains available when the plugin is switched off. */
@Composable
internal fun TripoPluginSettings(enabled: Boolean, onEnabled: (Boolean) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val profile = remember(context) { TripoProfile(context) }
    val scope = rememberCoroutineScope()
    var configured by remember { mutableStateOf<Boolean?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    suspend fun access(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        try {
            configured = withContext(Dispatchers.IO) {
                action()
                profile.revision() != null
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            configured = null
            error = "Could not access your Tripo profile. Unlock your device and try again."
        } finally {
            busy = false
        }
    }

    LaunchedEffect(profile) { access {} }
    Dialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)
    ) {
        TripoTheme {
            Surface(
                Modifier.fillMaxWidth().imePadding().testTag("tripo.settings"),
                shape = RoundedCornerShape(24.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    Modifier.verticalScroll(rememberScrollState()).padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    TripoMark("H3.5  ·  Paid cloud")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Enable Tripo 3D", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                        Switch(enabled, onCheckedChange = onEnabled, modifier = Modifier.testTag("tripo.enabled"))
                    }
                    Text("Type /tripo in a regular chat or select up to four views of one object in Image Studio. Review the inputs before sending.")
                    Text(
                        "Standard generation costs $TRIPO_CREDITS credits. Turning the plugin off stops future requests. Work already submitted can still incur charges.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall
                    )
                    configured?.let { saved ->
                        MeshTripoProfile(
                            configured = saved,
                            busy = busy,
                            onSave = { key -> scope.launch { access { profile.save(key) } } },
                            onRemove = { scope.launch { access { profile.clear() } } }
                        )
                    }
                    error?.let {
                        Text(it, color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = { scope.launch { access {} } }) { Text("Try again") }
                    }
                    TextButton(onClick = onDismiss, enabled = !busy, modifier = Modifier.align(Alignment.End)) { Text("Done") }
                }
            }
        }
    }
}
