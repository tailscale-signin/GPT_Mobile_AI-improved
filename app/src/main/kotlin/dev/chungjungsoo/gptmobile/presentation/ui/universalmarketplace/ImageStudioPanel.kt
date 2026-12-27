package dev.chungjungsoo.gptmobile.presentation.ui.universalmarketplace

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.studio.ImageStudioClient
import dev.chungjungsoo.gptmobile.studio.ImageStudioModels
import dev.chungjungsoo.gptmobile.studio.StudioPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ImageStudioPanel() {
    val context = LocalContext.current
    val defaults = StudioPreferences.observe()
    val scope = rememberCoroutineScope()
    var prompt by rememberSaveable { mutableStateOf("") }
    var negative by rememberSaveable { mutableStateOf("") }
    var seed by rememberSaveable { mutableStateOf("42") }
    var mode by rememberSaveable { mutableStateOf("Generate") }
    var source by remember { mutableStateOf<Uri?>(null) }
    var result by remember { mutableStateOf<Bitmap?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var status by rememberSaveable { mutableStateOf("") }
    var removeDialog by remember { mutableStateOf(false) }
    var modelRevision by remember { mutableStateOf(0) }
    val model = remember(modelRevision) { ImageStudioModels.model(context) }
    val importModel = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            job = scope.launch {
                try {
                    status = "Importing model"
                    withContext(Dispatchers.IO) { ImageStudioModels.importModel(context, uri) }
                    modelRevision++
                    status = "Model imported"
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    status = failure.message ?: "Model import failed"
                } finally {
                    job = null
                }
            }
        }
    }
    val selectImage = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { source = it }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        val bitmap = result
        if (uri != null && bitmap != null) {
            scope.launch {
                status = try {
                    withContext(Dispatchers.IO) {
                        checkNotNull(context.contentResolver.openOutputStream(uri)).use {
                            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                        }
                    }
                    "Image saved"
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    "Unable to save image"
                }
            }
        }
    }
    Column {
        Text("On-device image engine", style = MaterialTheme.typography.titleLarge)
        Text("Import a compatible Stable Diffusion model. Generation runs on this device.")
        if (defaults.isLoaded && !defaults.imageEnabled) Text("Enable Image Studio in Plugins & Tools to generate images.")
        Text(model?.let { "Model installed · %.2f GB".format(java.util.Locale.ROOT, it.length() / 1_000_000_000.0) } ?: "No model imported")
        Row {
            TextButton(enabled = job == null, onClick = { importModel.launch(arrayOf("application/octet-stream", "*/*")) }) {
                Text(if (model == null) "Import model" else "Replace model")
            }
            if (model != null) TextButton(enabled = job == null, onClick = { removeDialog = true }) { Text("Delete model") }
        }
        Row {
            listOf("Generate", "Edit", "Enhance").forEach {
                FilterChip(selected = mode == it, onClick = { mode = it }, label = { Text(it) }, enabled = job == null)
            }
        }
        OutlinedTextField(prompt, { prompt = it.take(2000) }, label = { Text("Describe the image") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(negative, { negative = it.take(2000) }, label = { Text("Negative prompt") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(seed, { seed = it.take(19).filter(Char::isDigit) }, label = { Text("Seed") })
        if (mode != "Generate") {
            TextButton(enabled = job == null, onClick = { selectImage.launch(arrayOf("image/*")) }) {
                Text(if (source == null) "Choose source image" else "Change source image")
            }
        }
        Button(
            enabled = defaults.imageEnabled &&
                job == null &&
                model != null &&
                prompt.isNotBlank() &&
                seed.toLongOrNull() != null &&
                (mode == "Generate" || source != null),
            onClick = {
                job = scope.launch {
                    try {
                        check(StudioPreferences.read(context).imageEnabled) { "Enable Image Studio in Plugins & Tools." }
                        status = "Generating locally. This can take several minutes."
                        result = ImageStudioClient.generate(
                            context,
                            prompt,
                            negative,
                            20,
                            checkNotNull(seed.toLongOrNull()),
                            if (mode == "Enhance") 0.25f else 0.65f,
                            if (mode == "Generate") null else source
                        )
                        status = "Image ready"
                    } catch (_: TimeoutCancellationException) {
                        status = "Image generation timed out"
                    } catch (cancelled: CancellationException) {
                        status = "Generation cancelled"
                        throw cancelled
                    } catch (failure: Exception) {
                        status = failure.message ?: "Image generation failed"
                    } finally {
                        job = null
                    }
                }
            }
        ) { Text(if (mode == "Generate") "Generate image" else "$mode image") }
        if (job != null) TextButton(onClick = { job?.cancel() }) { Text("Cancel") }
        result?.let {
            Image(it.asImageBitmap(), contentDescription = "Generated image", modifier = Modifier.fillMaxWidth().height(300.dp))
            TextButton(enabled = job == null, onClick = { save.launch("image-studio.png") }) { Text("Save image") }
        }
        Text(status)
    }
    if (removeDialog) {
        AlertDialog(
            onDismissRequest = { removeDialog = false },
            title = { Text("Delete imported model?") },
            text = { Text("This removes the app's imported copy. The original file stays untouched.") },
            confirmButton = {
                TextButton(onClick = {
                    removeDialog = false
                    try {
                        ImageStudioModels.remove(context)
                        modelRevision++
                        status = "Imported model deleted"
                    } catch (_: Exception) {
                        status = "Unable to delete model"
                    }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { removeDialog = false }) { Text("Cancel") } }
        )
    }
}
