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
import dev.chungjungsoo.gptmobile.PluginInstaller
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
    val install = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { files ->
        if (files.isNotEmpty()) {
            scope.launch {
                status = try {
                    withContext(Dispatchers.IO) { PluginInstaller.install(context, files) }
                    "Confirm the installation on Android"
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    "Installation failed. Check the release version and signing key."
                }
            }
        }
    }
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
        Button(enabled = RuntimePlugin.modular, onClick = {
            if (context.packageManager.canRequestPackageInstalls()) {
                install.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream"))
            } else {
                context.startActivity(PluginInstaller.permissionIntent(context))
            }
        }) { Text("Install or update plugin APKs") }
        Text("Select the matching plugin APKs and any required compute or speech APKs from the same release.")
        RuntimePlugin.entries.filter { RuntimePlugin.modular && it.available }.forEach { plugin ->
            androidx.compose.material3.TextButton(onClick = {
                scope.launch {
                    status = try {
                        withContext(Dispatchers.IO) { PluginInstaller.remove(context, plugin.id) }
                        "Confirm removal on Android"
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        "Unable to remove plugin"
                    }
                }
            }) { Text("Remove ${plugin.title}") }
        }
        Text(status)
        if (RuntimePlugin.IMAGES.available) {
            OutlinedTextField(seed, { seed = it.take(128) }, label = { Text("Landscape seed") })
            Button(onClick = { save.launch("landscape.png") }) { Text("Save offline landscape") }
            Text(status)
        }
    }
}
