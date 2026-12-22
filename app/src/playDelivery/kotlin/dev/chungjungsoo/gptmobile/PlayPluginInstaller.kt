package dev.chungjungsoo.gptmobile

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.android.play.core.splitinstall.SplitInstallHelper
import com.google.android.play.core.splitinstall.SplitInstallManagerFactory
import com.google.android.play.core.splitinstall.SplitInstallRequest
import com.google.android.play.core.splitinstall.SplitInstallSessionState
import com.google.android.play.core.splitinstall.SplitInstallStateUpdatedListener
import com.google.android.play.core.splitinstall.model.SplitInstallSessionStatus
import dev.chungjungsoo.gptmobile.presentation.ui.universalmarketplace.ImageStudioPanel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class PlayInstallState(
    val installed: Set<String> = emptySet(),
    val session: SplitInstallSessionState? = null,
    val requesting: Boolean = false,
    val message: String = ""
)

/** Tracks Play sessions independently of the marketplace screen. */
internal object PlayInstallSessions {
    private lateinit var context: Context
    private val manager by lazy { SplitInstallManagerFactory.create(context) }
    private val mutableState = MutableStateFlow(PlayInstallState())
    val state = mutableState.asStateFlow()
    private var initialized = false

    fun initialize(context: Context) {
        if (initialized) return
        this.context = context.applicationContext
        initialized = true
        manager.registerListener(SplitInstallStateUpdatedListener(::update))
        refresh()
        manager.sessionStates.addOnSuccessListener { sessions ->
            sessions.firstOrNull { isPluginSession(it) && !isTerminal(it.status()) }?.let(::update)
        }
    }

    private fun isPluginSession(state: SplitInstallSessionState): Boolean =
        state.moduleNames().any { name -> RuntimePlugin.entries.any { name in PlayPluginDelivery.modules(it) } }

    private fun isTerminal(status: Int): Boolean =
        status == SplitInstallSessionStatus.INSTALLED ||
            status == SplitInstallSessionStatus.FAILED ||
            status == SplitInstallSessionStatus.CANCELED

    fun refresh() {
        mutableState.value = mutableState.value.copy(installed = manager.installedModules)
    }

    private fun update(session: SplitInstallSessionState) {
        if (!isPluginSession(session)) return
        val current = mutableState.value.session
        if (current != null && current.sessionId() != session.sessionId()) return
        val message = when (session.status()) {
            SplitInstallSessionStatus.DOWNLOADING -> "Downloading plugins"
            SplitInstallSessionStatus.INSTALLING, SplitInstallSessionStatus.DOWNLOADED -> "Installing plugins"
            SplitInstallSessionStatus.INSTALLED -> "Plugin is ready"
            SplitInstallSessionStatus.FAILED -> "Download failed (${session.errorCode()}). Try again."
            SplitInstallSessionStatus.CANCELED -> "Download canceled"
            SplitInstallSessionStatus.REQUIRES_USER_CONFIRMATION -> "Google Play requires download confirmation."
            else -> "Preparing download"
        }
        if (session.status() == SplitInstallSessionStatus.INSTALLED) {
            SplitInstallHelper.updateAppInfo(context)
        }
        mutableState.value = PlayInstallState(
            installed = manager.installedModules,
            session = session.takeUnless { isTerminal(it.status()) },
            message = message
        )
    }

    fun install(plugin: RuntimePlugin) {
        val current = mutableState.value
        if (current.requesting || current.session != null) return
        val missing = PlayPluginDelivery.modules(plugin) - manager.installedModules
        if (missing.isEmpty()) {
            refresh()
            return
        }
        val request = SplitInstallRequest.newBuilder().apply { missing.forEach { addModule(it) } }.build()
        mutableState.value = current.copy(requesting = true, message = "Requesting ${plugin.title}")
        manager.startInstall(request)
            .addOnSuccessListener { id ->
                manager.getSessionState(id)
                    .addOnSuccessListener(::update)
                    .addOnFailureListener {
                        mutableState.value = mutableState.value.copy(
                            requesting = false,
                            message = "Could not recover the download session. Open Marketplace to retry."
                        )
                    }
            }
            .addOnFailureListener {
                mutableState.value = mutableState.value.copy(requesting = false, message = it.message ?: "Google Play could not start the download.")
            }
    }

    fun confirm(activity: Activity, session: SplitInstallSessionState, requestCode: Int): Boolean =
        runCatching { manager.startConfirmationDialogForResult(session, activity, requestCode) }.getOrDefault(false)

    fun cancel(id: Int) {
        manager.cancelInstall(id).addOnFailureListener {
            mutableState.value = mutableState.value.copy(message = it.message ?: "Could not cancel the download.")
        }
    }

    fun remove(modules: Set<String>, onSuccess: () -> Unit, onFailure: (String) -> Unit) {
        manager.deferredUninstall(modules.toList())
            .addOnSuccessListener { onSuccess() }
            .addOnFailureListener { onFailure(it.message ?: "Google Play could not request removal.") }
    }

    fun removalMessage(message: String) {
        mutableState.value = mutableState.value.copy(message = message)
    }
}

private tailrec fun activityFrom(context: Context): Activity? = when (context) {
    is Activity -> context
    is ContextWrapper -> if (context.baseContext !== context) activityFrom(context.baseContext) else null
    else -> null
}

@Composable
internal fun PlayPluginInstaller() {
    val context = LocalContext.current
    val state by PlayInstallSessions.state.collectAsState()
    val preferences = remember(context) { context.getSharedPreferences("play-plugin-removal", Context.MODE_PRIVATE) }
    var pendingRemoval by remember(context) {
        mutableStateOf(preferences.getStringSet("plugins", emptySet()).orEmpty().toSet())
    }
    var removalInFlight by remember { mutableStateOf(false) }
    var confirmedSession by rememberSaveable { mutableStateOf<Int?>(null) }
    val session = state.session

    LaunchedEffect(Unit) { PlayInstallSessions.refresh() }
    LaunchedEffect(session?.sessionId(), session?.status()) {
        if (session?.status() == SplitInstallSessionStatus.REQUIRES_USER_CONFIRMATION &&
            confirmedSession != session.sessionId()
        ) {
            val activity = activityFrom(context)
            if (activity != null && PlayInstallSessions.confirm(activity, session, 8142)) {
                confirmedSession = session.sessionId()
            } else {
                PlayInstallSessions.removalMessage("Open Plugin Marketplace to confirm the download.")
            }
        }
    }
    LaunchedEffect(pendingRemoval, state.installed) {
        val remaining = pendingRemoval.intersect(state.installed)
        if (remaining != pendingRemoval) {
            pendingRemoval = remaining
            preferences.edit().putStringSet("plugins", remaining).apply()
        }
        while (remaining.isNotEmpty()) {
            delay(15_000L)
            PlayInstallSessions.refresh()
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        RuntimePlugin.entries.forEach { plugin ->
            val installed = state.installed.containsAll(PlayPluginDelivery.modules(plugin))
            val removing = plugin.id in pendingRemoval
            Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(plugin.title, style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (removing) {
                            "Removal requested"
                        } else if (installed) {
                            "Installed and ready"
                        } else {
                            "Optional plugin"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!installed) {
                            OutlinedButton(
                                enabled = !state.requesting && session == null && !removalInFlight,
                                onClick = { PlayInstallSessions.install(plugin) }
                            ) { Text("Install") }
                        } else {
                            TextButton(enabled = !removing && !removalInFlight && session == null, onClick = {
                                val removable = RuntimePlugin.removableModules(plugin, state.installed)
                                if (removable.isNotEmpty()) {
                                    removalInFlight = true
                                    PlayInstallSessions.remove(removable, {
                                        pendingRemoval = pendingRemoval + plugin.id
                                        preferences.edit().putStringSet("plugins", pendingRemoval).apply()
                                        removalInFlight = false
                                        PlayInstallSessions.removalMessage("Removal requested. Google Play will remove the plugin in the background.")
                                    }, {
                                        removalInFlight = false
                                        PlayInstallSessions.removalMessage(it)
                                    })
                                }
                            }) { Text("Remove") }
                        }
                    }
                }
            }
        }
        if (session?.status() == SplitInstallSessionStatus.DOWNLOADING) {
            val total = session.totalBytesToDownload()
            val fraction = if (total > 0) (session.bytesDownloaded().toFloat() / total).coerceIn(0f, 1f) else 0f
            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
        }
        session?.let { TextButton(onClick = { PlayInstallSessions.cancel(it.sessionId()) }) { Text("Cancel download") } }
        if (state.message.isNotEmpty()) Text(state.message, style = MaterialTheme.typography.bodyMedium)
        if (state.installed.containsAll(PlayPluginDelivery.modules(RuntimePlugin.IMAGES))) ImageStudioPanel()
    }
}
