package dev.chungjungsoo.gptmobile.presentation.ui.universalmarketplace

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import dev.chungjungsoo.gptmobile.RuntimePlugin
import dev.chungjungsoo.gptmobile.studio.Artwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun RuntimeMarketplace() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var seed by rememberSaveable { mutableStateOf("Sunset") }
    var status by rememberSaveable { mutableStateOf("") }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        if (uri != null) {
            val name = seed
            scope.launch {
                status = try {
                    withContext(Dispatchers.IO) {
                        RuntimePlugin.IMAGES.requireInstalled()
                        val image = Artwork.landscape(name)
                        try {
                            checkNotNull(context.contentResolver.openOutputStream(uri)).use {
                                check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
                            }
                        } finally {
                            image.recycle()
                        }
                    }
                    "Landscape saved"
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    "Unable to save the landscape"
                }
            }
        }
    }
    Column {
        RuntimePlugin.entries.forEach { plugin ->
            Text(plugin.title + if (plugin.available) " · Installed" else " · Optional (${plugin.id})")
        }
        if (RuntimePlugin.entries.any { !it.available }) {
            Text("Use the split installer with this release. Existing profiles and model files stay on this device.")
        }
        if (RuntimePlugin.IMAGES.available) {
            OutlinedTextField(seed, { seed = it.take(128) }, label = { Text("Landscape seed") })
            Button(onClick = { save.launch("landscape.png") }) { Text("Save offline landscape") }
            Text(status)
        }
    }
}
