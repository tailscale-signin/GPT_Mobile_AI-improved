package dev.chungjungsoo.gptmobile.presentation.ui.studio

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.presentation.common.FadingDialog
import dev.chungjungsoo.gptmobile.studio.StudioDeviceVision
import dev.chungjungsoo.gptmobile.studio.StudioVisionPack
import dev.chungjungsoo.gptmobile.util.OfflinePhotoOcr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private suspend fun readPicture(context: Context, photo: Bitmap): String {
    val result = OfflinePhotoOcr.read(context, timeoutMillis = 30_000, waitForSlot = true) {
        // OCR takes ownership. Never hand it the editor's live preview bitmap.
        checkNotNull(photo.copy(Bitmap.Config.ARGB_8888, false))
    } ?: return "Text recognition is busy. Try again."
    val text = result.lines.joinToString("\n") { it.text }
    return when {
        text.isBlank() -> "No readable text found."
        result.incomplete -> "Partial text\n$text"
        else -> text
    }
}

@Composable
internal fun StudioVisionDialog(
    photo: Bitmap,
    privateMode: Boolean,
    onClose: () -> Unit,
    onRefresh: (Boolean) -> Unit,
    onCutout: (() -> Unit)? = null
) = key(photo, privateMode) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var installed by remember { mutableStateOf<Boolean?>(null) }
    var downloadable by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        downloadable = !privateMode &&
            withContext(Dispatchers.IO) {
                PrivacyModeStore.auditPolicySnapshot()?.enabled == false && !PrivacyModeStore.active()
            }
        installed = withContext(Dispatchers.IO) { StudioDeviceVision.installed(context) }
    }

    fun work(failure: String, block: suspend () -> String) {
        if (busy) return
        message = ""
        busy = true
        scope.launch {
            try {
                message = block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = failure
            } finally {
                busy = false
            }
        }
    }

    FadingDialog(
        onDismissRequest = onClose,
        properties = DialogProperties(securePolicy = if (privateMode) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit)
    ) {
        Surface(shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.testTag("studio.vision")) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("On-device tools", style = MaterialTheme.typography.titleLarge)
                Text("Photos stay on this device.", style = MaterialTheme.typography.bodyMedium)
                if (onCutout != null) {
                    TextButton(
                        enabled = !busy,
                        onClick = { work("Could not read this photo.") { readPicture(context, photo) } }
                    ) { Text("Read text") }
                }
                if (busy || installed == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (installed == true) {
                    if (onCutout != null) {
                        Button(onClick = onCutout, enabled = !busy) { Text("Cut out center subject") }
                    }
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            work("Object recognition is unavailable.") {
                                StudioDeviceVision.objects(context, photo).joinToString(", ").ifEmpty { "No familiar objects found." }
                            }
                        }
                    ) { Text("Identify objects") }
                    Text("DeepLab recognizes 20 common categories. Results are approximate.", style = MaterialTheme.typography.bodySmall)
                    if (!privateMode) {
                        TextButton(
                            enabled = !busy,
                            onClick = {
                                work("Could not remove the models.") {
                                    StudioVisionPack.remove(context)
                                    installed = false
                                    onRefresh(false)
                                    "Subject tools removed."
                                }
                            }
                        ) { Text("Remove subject tools") }
                    }
                } else if (installed == false) {
                    if (downloadable) {
                        Text("Install MediaPipe Magic Touch and DeepLab from Google for tap selection, cutouts and object recognition. The 9 MB download contains models only.")
                        Button(
                            enabled = !busy,
                            onClick = {
                                work("Could not install the models. Check privacy settings, connection and storage.") {
                                    StudioVisionPack.install(context, privateMode)
                                    installed = true
                                    onRefresh(true)
                                    "Subject tools ready. Tap an object in the brush editor to select it."
                                }
                            }
                        ) { Text("Install subject tools · 9 MB") }
                    } else {
                        Text("Install subject tools outside private mode to use offline selection and cutouts here.")
                    }
                }
                if (message.isNotBlank()) {
                    if (privateMode) Text(message) else SelectionContainer { Text(message) }
                }
                TextButton(onClick = onClose) { Text(if (busy) "Cancel" else "Done") }
            }
        }
    }
}
