package dev.chungjungsoo.gptmobile.presentation.ui.studio

import android.content.ClipData
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.studio.StudioImage
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun StudioExport(image: StudioImage, shareOnly: Boolean = false, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val source = File(image.path)
    val mime = when (source.extension) {
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        else -> return
    }
    var busy by remember { mutableStateOf(false) }
    fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Toast.makeText(context, "Couldn’t export this image. Check storage and try again.", Toast.LENGTH_LONG).show()
            } finally {
                busy = false
            }
        }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mime)) { uri ->
        if (uri != null) {
            perform {
                withContext(Dispatchers.IO) {
                    source.inputStream().use { input ->
                        checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { output ->
                            check(input.copyTo(output) == image.sizeBytes)
                        }
                    }
                }
                Toast.makeText(context, "Image saved", Toast.LENGTH_SHORT).show()
            }
        }
    }
    if (!shareOnly) {
        IconButton(onClick = { save.launch("Nexus-${image.createdAt}.${source.extension}") }, enabled = !busy, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Rounded.Download, "Save original image", Modifier.size(22.dp), tint = tint)
        }
        return
    }
    StudioAction(Icons.Rounded.Share, "Share image", enabled = !busy) {
        perform {
            val uri = withContext(Dispatchers.IO) {
                val directory = File(context.cacheDir, "chat-exports/studio")
                check(directory.isDirectory || directory.mkdirs())
                val cutoff = System.currentTimeMillis() - 86_400_000L
                directory.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
                val copy = File.createTempFile("Nexus-", ".${source.extension}", directory)
                try {
                    source.inputStream().use { input ->
                        copy.outputStream().use { output -> check(input.copyTo(output) == image.sizeBytes) }
                    }
                    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", copy)
                } catch (failure: Exception) {
                    copy.delete()
                    throw failure
                }
            }
            val share = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newUri(context.contentResolver, "Image", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(share, "Share image"))
        }
    }
}
