package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.content.ClipData
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.llama.AdvancedSettings
import dev.chungjungsoo.gptmobile.llama.AdvancedSettingsJson
import dev.chungjungsoo.gptmobile.llama.LlamaLaunchSettings
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

internal fun AdvancedSettings.launchSettings() = LlamaLaunchSettings(
    gpuLayers = when (nGpuLayers) {
        -1 -> "auto"
        -2 -> "all"
        else -> nGpuLayers.toString()
    },
    fitTarget = fitTargetMiB,
    parallel = nParallel.toString(),
    perSlot = kvUnifiedPerSlot.toString(),
    includePerSlot = limitContextPerSlot
)

@Composable
internal fun LlamaLaunchFields(settings: LlamaLaunchSettings, update: (LlamaLaunchSettings) -> Unit) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var copied by remember(settings) { mutableStateOf(false) }
    Text("Windows Gateway startup", style = MaterialTheme.typography.titleSmall)
    Text(
        "Save here to keep a phone preset. In Gateway settings, open Models and capacity to send it to an opted-in PC. For older installations, copy the fields into data/llama-server.json on Windows.",
        style = MaterialTheme.typography.bodySmall
    )
    LaunchResourceFields(settings, update)
    if (!settings.includePerSlot) {
        Text("For manual setup, remove any previous kv_unified_per_slot field from the Windows file.", style = MaterialTheme.typography.bodySmall)
    }
    OutlinedButton(
        enabled = settings.error == null,
        onClick = {
            scope.launch {
                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("llama-server settings", settings.export())))
                copied = true
            }
        }
    ) { Text(if (copied) "Copied launch settings" else "Copy Windows launch settings") }
}

@Composable
private fun LaunchResourceFields(settings: LlamaLaunchSettings, update: (LlamaLaunchSettings) -> Unit) {
    LaunchField("GPU layers", settings.gpuLayers, "Use auto, all or a layer count.") { update(settings.copy(gpuLayers = it)) }
    LaunchField("GPU reserve (MiB)", settings.fitTarget, "For multiple GPUs, separate amounts with commas.") { update(settings.copy(fitTarget = it)) }
    LaunchField("Parallel slots", settings.parallel, "Use −1 for automatic selection.") { update(settings.copy(parallel = it)) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Limit context per slot", Modifier.weight(1f))
        Switch(checked = settings.includePerSlot, onCheckedChange = { update(settings.copy(includePerSlot = it)) })
    }
    if (settings.includePerSlot) {
        LaunchField("Context per slot (tokens)", settings.perSlot, "A larger limit or more slots can use more memory.") { update(settings.copy(perSlot = it)) }
    }
    settings.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
}

internal fun launchSettingsSummary(value: JsonElement): String {
    val fields = value as? JsonObject ?: return "Unconfirmed"
    if (fields.isEmpty()) return "Use PC file settings"
    val launch = LlamaLaunchSettings.fromGateway(fields) ?: return "Invalid settings"
    val slots = if (launch.parallel == "-1") "auto" else launch.parallel
    val context = if (launch.includePerSlot) "${launch.perSlot} tokens per slot" else "no per-slot override"
    return "GPU layers ${launch.gpuLayers} · reserve ${launch.fitTarget} MiB · slots $slots · $context"
}

@Composable
internal fun GatewayLlamaLaunchEditor(
    confirmed: JsonObject,
    requested: JsonObject,
    enabled: Boolean,
    onChange: (JsonObject) -> Unit
) {
    var editing by remember { mutableStateOf(false) }
    Text("Next llama-server launch", style = MaterialTheme.typography.titleSmall)
    Text("On PC · ${launchSettingsSummary(confirmed)}", style = MaterialTheme.typography.bodySmall)
    if (requested != confirmed) Text("Draft · ${launchSettingsSummary(requested)}", style = MaterialTheme.typography.bodySmall)
    Text("Choose Apply settings to save these limits for the next launch. The running server stays unchanged.", style = MaterialTheme.typography.bodySmall)
    OutlinedButton(onClick = { editing = true }, enabled = enabled) { Text("Edit launch settings") }
    if (requested.isNotEmpty()) {
        TextButton(onClick = { onChange(JsonObject(emptyMap())) }, enabled = enabled) { Text("Use PC file settings") }
    }
    if (!editing) return

    val context = LocalContext.current.applicationContext
    val phone by produceState<LlamaLaunchSettings?>(null, context) {
        value = withContext(Dispatchers.IO) {
            val saved = context.getSharedPreferences("llama_settings", Context.MODE_PRIVATE).getString("advanced_settings", null)
            AdvancedSettingsJson.decode(saved).launchSettings()
        }
    }
    val preset = phone ?: return
    var fields by remember(requested) { mutableStateOf(LlamaLaunchSettings.fromGateway(requested) ?: preset) }
    FadingAlertDialog(
        title = { Text("Next llama-server launch") },
        onDismissRequest = { editing = false },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (requested.isEmpty()) "Start with the phone preset. Applying it replaces all four PC resource settings." else "These overrides replace all four PC resource settings together.",
                    style = MaterialTheme.typography.bodySmall
                )
                LaunchResourceFields(fields) { fields = it }
                TextButton(onClick = { fields = preset }, enabled = fields != preset) { Text("Use phone preset") }
            }
        },
        confirmButton = {
            TextButton(
                enabled = enabled && fields.error == null,
                onClick = {
                    onChange(fields.gatewayValue())
                    editing = false
                }
            ) { Text("Add to draft") }
        },
        dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } }
    )
}

@Composable
private fun LaunchField(label: String, value: String, hint: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        modifier = Modifier.fillMaxWidth(),
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        supportingText = { Text(hint) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
        singleLine = true
    )
}
