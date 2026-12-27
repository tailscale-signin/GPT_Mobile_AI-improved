package dev.chungjungsoo.gptmobile.presentation.ui.universalmarketplace

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioLaunch
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioSession
import dev.chungjungsoo.gptmobile.studio.ImageStudioModels
import dev.chungjungsoo.gptmobile.studio.StudioPreferences
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ImageStudioPanel() {
    // RuntimeMarketplace installs StudioEntry above both delivery variants. It owns the single dialog.
    val session = hiltViewModel<StudioSession>(key = "studio-market")
    ImageStudioPanelContent(session::show)
}

@Composable
internal fun ImageStudioPanelContent(onOpen: (StudioLaunch) -> Unit) {
    val context = LocalContext.current.applicationContext
    val defaults = StudioPreferences.observe()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var removeDialog by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    val bytes by produceState<Long?>(null, context, revision) {
        value = withContext(Dispatchers.IO) { ImageStudioModels.model(context)?.length() ?: 0L }
    }
    val installed = (bytes ?: 0L) > 0L
    fun changeModel(progress: String, success: String, change: () -> Unit) {
        if (busy) return
        busy = true
        status = progress
        scope.launch {
            try {
                withContext(Dispatchers.IO) { change() }
                status = success
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                status = failure.message ?: "Unable to update the installed model."
            } finally {
                revision++
                busy = false
            }
        }
    }
    val importModel = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            changeModel("Importing model…", "Model imported") { ImageStudioModels.importModel(context, uri) }
        }
    }
    Column {
        Text("On-device image engine", style = MaterialTheme.typography.titleLarge)
        Text("Import a compatible Stable Diffusion model in GGUF or safetensors format.")
        Text(
            when {
                bytes == null -> "Checking installed model…"
                installed -> "Model installed · %.2f GB".format(Locale.ROOT, checkNotNull(bytes) / 1_000_000_000.0)
                else -> "No model imported"
            }
        )
        Row {
            TextButton(enabled = !busy && bytes != null, onClick = { importModel.launch(arrayOf("application/octet-stream", "*/*")) }) {
                Text(if (installed) "Replace model" else "Import model")
            }
            if (installed) TextButton(enabled = !busy, onClick = { removeDialog = true }) { Text("Delete model") }
        }
        if (status.isNotEmpty()) Text(status)
        if (defaults.isLoaded && !defaults.imageEnabled) {
            Text("Enable Image Studio in Plugins & Tools to generate images.")
        } else if (installed && defaults.imageEnabled) {
            Button(
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    // This shortcut explicitly selects Device for one draft. Keep incompatible options
                    // visible for review, without allowing a saved remote profile to trigger discovery.
                    val current = StudioPreferences.read(context)
                    if (current.imageEnabled && !busy) {
                        val form = current.image
                        val local = form.copy(route = StudioRoute.DEVICE, key = form.key.takeIf { form.route == StudioRoute.DEVICE })
                        onOpen(StudioLaunch(initialForm = local))
                    }
                }
            ) { Text("Open Image Studio on device") }
        }
    }
    if (removeDialog) {
        AlertDialog(
            onDismissRequest = { removeDialog = false },
            title = { Text("Delete imported model?") },
            text = { Text("This removes the app's imported copy. The original file stays untouched.") },
            confirmButton = {
                TextButton(onClick = {
                    removeDialog = false
                    changeModel("Deleting model…", "Imported model deleted") { ImageStudioModels.remove(context) }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { removeDialog = false }) { Text("Cancel") } }
        )
    }
}
