package dev.chungjungsoo.gptmobile

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.google.android.play.core.splitinstall.SplitInstallManagerFactory
import com.google.android.play.core.splitinstall.SplitInstallRequest
import com.google.android.play.core.splitinstall.SplitInstallSessionState
import com.google.android.play.core.splitinstall.SplitInstallStateUpdatedListener
import com.google.android.play.core.splitinstall.model.SplitInstallSessionStatus
import dev.chungjungsoo.gptmobile.presentation.ui.universalmarketplace.ImageStudioPanel

private tailrec fun activityFrom(context: Context): Activity? = when (context) {
    is Activity -> context
    is ContextWrapper -> if (context.baseContext !== context) activityFrom(context.baseContext) else null
    else -> null
}

/** Play owns installation and updates. The app only requests the module and observes its session. */
@Composable
internal fun PlayImageInstaller() {
    val context = LocalContext.current
    val manager = remember(context) { SplitInstallManagerFactory.create(context.applicationContext) }
    var installed by remember { mutableStateOf(PlayPluginDelivery.IMAGE_MODULE in manager.installedModules) }
    var sessionId by remember { mutableStateOf<Int?>(null) }
    var progress by remember { mutableStateOf<Float?>(null) }
    var message by remember { mutableStateOf("") }

    DisposableEffect(manager, context) {
        fun update(state: SplitInstallSessionState) {
            if (PlayPluginDelivery.IMAGE_MODULE !in state.moduleNames()) return
            sessionId = state.sessionId()
            when (state.status()) {
                SplitInstallSessionStatus.REQUIRES_USER_CONFIRMATION -> {
                    val activity = activityFrom(context)
                    if (activity == null || !manager.startConfirmationDialogForResult(state, activity, 8142)) {
                        message = "Open Plugin Marketplace to confirm the download."
                        sessionId = null
                    }
                }
                SplitInstallSessionStatus.DOWNLOADING -> {
                    val total = state.totalBytesToDownload()
                    progress = if (total > 0) (state.bytesDownloaded().toFloat() / total).coerceIn(0f, 1f) else 0f
                    message = "Downloading Image Studio"
                }
                SplitInstallSessionStatus.INSTALLING, SplitInstallSessionStatus.DOWNLOADED -> {
                    progress = 1f
                    message = "Installing Image Studio"
                }
                SplitInstallSessionStatus.INSTALLED -> {
                    installed = true
                    sessionId = null
                    progress = null
                    message = "Image Studio is ready"
                }
                SplitInstallSessionStatus.FAILED, SplitInstallSessionStatus.CANCELED -> {
                    sessionId = null
                    progress = null
                    message = if (state.status() == SplitInstallSessionStatus.CANCELED) "Download canceled" else "Download failed (${state.errorCode()})"
                }
            }
        }
        val listener = SplitInstallStateUpdatedListener(::update)
        manager.registerListener(listener)
        // Reattach to a download started before the screen was recreated.
        manager.sessionStates.addOnSuccessListener { states ->
            states.filter { PlayPluginDelivery.IMAGE_MODULE in it.moduleNames() }.forEach(::update)
        }
        onDispose { manager.unregisterListener(listener) }
    }

    Column {
        Text("Image Studio")
        TextButton(enabled = !installed && sessionId == null, onClick = {
            message = "Requesting Image Studio"
            sessionId = -1
            val request = SplitInstallRequest.newBuilder().addModule(PlayPluginDelivery.IMAGE_MODULE).build()
            manager.startInstall(request)
                .addOnSuccessListener { id -> if (sessionId == -1) sessionId = id }
                .addOnFailureListener { failure ->
                    sessionId = null
                    message = failure.message ?: "Google Play could not start the download."
                }
        }) { Text(if (installed) "Installed" else "Install") }
        progress?.let { value -> LinearProgressIndicator(progress = { value }) }
        sessionId?.takeIf { it > 0 }?.let { id ->
            TextButton(onClick = { manager.cancelInstall(id) }) { Text("Cancel download") }
        }
        if (message.isNotEmpty()) Text(message)
        if (installed) ImageStudioPanel()
    }
}
