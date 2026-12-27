package dev.chungjungsoo.gptmobile.presentation.ui.studio

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import dev.chungjungsoo.gptmobile.presentation.common.FadingDialog
import dev.chungjungsoo.gptmobile.studio.StudioCloudOcr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@Composable
internal fun StudioCloudOcrDialog(photo: Bitmap, privateMode: Boolean, onClose: () -> Unit) {
    if (privateMode) return
    key(photo, privateMode) { StudioCloudOcrReview(photo, privateMode, onClose) }
}

@Composable
private fun StudioCloudOcrReview(photo: Bitmap, privateMode: Boolean, onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var profiles by remember { mutableStateOf(listOf<StudioCloudOcr.Profile>()) }
    var selected by remember { mutableStateOf<StudioCloudOcr.Profile?>(null) }
    var busy by remember { mutableStateOf(true) }
    var message by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        try {
            profiles = StudioCloudOcr.profiles(context, privateMode)
            if (profiles.isEmpty()) message = "Connect an OCR profile in Free Image Providers and check your privacy and billing settings."
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            message = "Unable to read your OCR profiles."
        } finally {
            busy = false
        }
    }

    FadingDialog(
        onDismissRequest = onClose,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)
    ) {
        Surface(shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.testTag("studio.ocr.review")) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Cloud text recognition", style = MaterialTheme.typography.titleLarge)
                val choice = selected
                when {
                    busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    message.isNotEmpty() -> SelectionContainer { Text(message) }
                    choice == null -> {
                        Text("Choose a provider to review. For offline recognition, open On-device tools.")
                        for (profile in profiles) {
                            TextButton(onClick = { selected = profile }, enabled = profile.remaining > 0) {
                                Text("${profile.source.title} · ${profile.remaining} left locally")
                            }
                        }
                    }
                    else -> {
                        Image(photo.asImageBitmap(), "Entire photo for recognition", Modifier.fillMaxWidth().height(150.dp))
                        Text("${choice.source.title} will receive this entire photo as a JPEG without camera metadata. Avoid sensitive photos.")
                        Text(choice.source.warning)
                        Text("Uses one request. Local limits do not track other devices or provider charges.")
                        Button(
                            modifier = Modifier.testTag("studio.ocr.submit"),
                            onClick = {
                                if (busy) return@Button
                                busy = true
                                scope.launch {
                                    try {
                                        message = withTimeoutOrNull(60_000) {
                                            StudioCloudOcr.send(context, privateMode, choice, photo).ifBlank { "No readable text found." }
                                        } ?: "The provider timed out. The request may have counted."
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        message = "Could not read this photo. Check the profile, privacy settings and quota."
                                    } finally {
                                        busy = false
                                    }
                                }
                            }
                        ) { Text("Send photo to ${choice.source.title}") }
                        TextButton(onClick = { selected = null }) { Text("Change provider") }
                    }
                }
                TextButton(onClick = onClose) { Text(if (busy) "Cancel" else "Done") }
            }
        }
    }
}
