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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.android.play.core.splitinstall.SplitInstallHelper
import com.google.android.play.core.splitinstall.SplitInstallManagerFactory
import com.google.android.play.core.splitinstall.SplitInstallRequest
import com.google.android.play.core.splitinstall.SplitInstallSessionState
import com.google.android.play.core.splitinstall.SplitInstallStateUpdatedListener
import com.google.android.play.core.splitinstall.model.SplitInstallSessionStatus
import dev.chungjungsoo.gptmobile.presentation.ui.universalmarketplace.ImageStudioPanel
import kotlinx.coroutines.delay

private tailrec fun activityFrom(context: Context): Activity? = when (context) {
    is Activity -> context
    is ContextWrapper -> if (context.baseContext !== context) activityFrom(context.baseContext) else null
    else -> null
}

/** Play manages code installation and updates. Request shared dependencies in the same session. */
@Composable
internal fun PlayPluginInstaller() {
    val context = LocalContext.current
    val manager = remember(context) { SplitInstallManagerFactory.create(context.applicationContext) }
    var modules by remember { mutableStateOf(manager.installedModules) }
    var sessionId by rememberSaveable { mutableStateOf<Int?>(null) }
    var activeModules by remember { mutableStateOf<Set<String>>(emptySet()) }
    var progress by remember { mutableStateOf<Float?>(null) }
    var message by remember { mutableStateOf("") }
    var removalInFlight by remember { mutableStateOf(false) }
    val preferences = remember(context) { context.getSharedPreferences("play-plugin-removal", Context.MODE_PRIVATE) }
    var pendingRemoval by remember(context) {
        mutableStateOf(preferences.getStringSet("plugins", emptySet()).orEmpty().toSet())
    }
    fun refreshInstalled() {
        modules = manager.installedModules
        val remaining = pendingRemoval.filterTo(mutableSetOf()) { it in modules }
        if (remaining != pendingRemoval) {
            pendingRemoval = remaining
            preferences.edit().putStringSet("plugins", remaining).apply()
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, manager) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshInstalled()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(pendingRemoval) {
        while (pendingRemoval.isNotEmpty()) {
            refreshInstalled()
            delay(15_000L)
        }
    }

    DisposableEffect(manager, context) {
        fun update(state: SplitInstallSessionState) {
            val requested = state.moduleNames().toSet()
            if (sessionId != null && sessionId != -1 && sessionId != state.sessionId()) return
            if (requested.none { name -> RuntimePlugin.entries.any { name in PlayPluginDelivery.modules(it) } }) return
            sessionId = state.sessionId()
            activeModules = requested
            when (state.status()) {
                SplitInstallSessionStatus.REQUIRES_USER_CONFIRMATION -> {
                    val activity = activityFrom(context)
                    val shown = activity != null &&
                        runCatching {
                            manager.startConfirmationDialogForResult(state, activity, 8142)
                        }.getOrDefault(false)
                    if (!shown) {
                        message = "Open Plugin Marketplace to confirm the download."
                        sessionId = null
                        activeModules = emptySet()
                    }
                }
                SplitInstallSessionStatus.DOWNLOADING -> {
                    val total = state.totalBytesToDownload()
                    progress = if (total > 0) (state.bytesDownloaded().toFloat() / total).coerceIn(0f, 1f) else 0f
                    message = "Downloading plugins"
                }
                SplitInstallSessionStatus.INSTALLING, SplitInstallSessionStatus.DOWNLOADED -> {
                    progress = 1f
                    message = "Installing plugins"
                }
                SplitInstallSessionStatus.INSTALLED -> {
                    SplitInstallHelper.updateAppInfo(context.applicationContext)
                    modules = manager.installedModules
                    sessionId = null
                    activeModules = emptySet()
                    progress = null
                    message = "Plugin is ready"
                }
                SplitInstallSessionStatus.FAILED, SplitInstallSessionStatus.CANCELED -> {
                    sessionId = null
                    activeModules = emptySet()
                    progress = null
                    message = if (state.status() == SplitInstallSessionStatus.CANCELED) "Download canceled" else "Download failed (${state.errorCode()})"
                }
            }
        }
        val listener = SplitInstallStateUpdatedListener(::update)
        manager.registerListener(listener)
        manager.sessionStates.addOnSuccessListener { states ->
            states.firstOrNull { it.moduleNames().isNotEmpty() }?.let(::update)
        }
        onDispose { manager.unregisterListener(listener) }
    }

    Column {
        RuntimePlugin.entries.forEach { plugin ->
            val required = PlayPluginDelivery.modules(plugin)
            val installed = modules.containsAll(required)
            Text(plugin.title)
            val removing = plugin.id in pendingRemoval
            Text(
                when {
                    removing -> "Removal requested"
                    installed -> "Installed"
                    else -> "Optional"
                }
            )
            TextButton(enabled = !installed && !removalInFlight && sessionId == null, onClick = {
                val missing = required - manager.installedModules
                if (missing.isEmpty()) {
                    modules = manager.installedModules
                } else {
                    val builder = SplitInstallRequest.newBuilder()
                    missing.forEach { builder.addModule(it) }
                    sessionId = -1
                    activeModules = missing
                    message = "Requesting ${plugin.title}"
                    manager.startInstall(builder.build())
                        .addOnSuccessListener { id -> if (sessionId == -1) sessionId = id }
                        .addOnFailureListener { failure ->
                            sessionId = null
                            activeModules = emptySet()
                            message = failure.message ?: "Google Play could not start the download."
                        }
                }
            }) { Text(if (installed) "Installed" else "Install") }
            if (installed) {
                TextButton(enabled = !removing && !removalInFlight && sessionId == null, onClick = {
                    val removable = RuntimePlugin.removableModules(plugin, manager.installedModules)
                    if (removable.isNotEmpty()) {
                        removalInFlight = true
                        manager.deferredUninstall(removable.toList())
                            .addOnSuccessListener {
                                pendingRemoval = pendingRemoval + plugin.id
                                preferences.edit().putStringSet("plugins", pendingRemoval).apply()
                                message = "Removal requested. Google Play will remove the plugin in the background."
                                removalInFlight = false
                            }
                            .addOnFailureListener {
                                message = it.message ?: "Google Play could not request removal."
                                removalInFlight = false
                            }
                    }
                }) { Text("Remove") }
            }
        }
        progress?.let { value -> LinearProgressIndicator(progress = { value }) }
        sessionId?.takeIf { it > 0 && activeModules.isNotEmpty() }?.let { id ->
            TextButton(onClick = { manager.cancelInstall(id) }) { Text("Cancel download") }
        }
        if (message.isNotEmpty()) Text(message)
        if (modules.containsAll(PlayPluginDelivery.modules(RuntimePlugin.IMAGES))) ImageStudioPanel()
    }
}
