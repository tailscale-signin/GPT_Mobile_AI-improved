package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.agent.ChatPluginSuggestion
import dev.chungjungsoo.gptmobile.data.agent.ChatPluginSuggestions
import dev.chungjungsoo.gptmobile.data.catalog.MarketplaceRuntime
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionType
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.presentation.common.FadingDialog
import dev.chungjungsoo.gptmobile.presentation.ui.mcp.MarketplaceViewModel
import dev.chungjungsoo.gptmobile.presentation.ui.mcp.McpMarketplaceScreen
import dev.chungjungsoo.gptmobile.presentation.ui.mcp.NativePluginSettings
import dev.chungjungsoo.gptmobile.presentation.ui.setting.ToolConnectionsViewModel

/** The draft remains in the composer until the user chooses to send it. */
@Composable
internal fun rememberPluginAwareSubmission(chat: ChatViewModel, submit: () -> Unit, openProfileSettings: (String) -> Unit): () -> Unit {
    val context = LocalContext.current
    val marketplace: MarketplaceViewModel = hiltViewModel()
    val installations by marketplace.installations.collectAsStateWithLifecycle()
    val marketState by marketplace.uiState.collectAsStateWithLifecycle()
    var pending by remember { mutableStateOf<ChatPluginSuggestion?>(null) }
    var pendingText by remember { mutableStateOf("") }
    var openMarketplace by remember { mutableStateOf(false) }
    var applying by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    fun sendDraft() {
        pending = null
        message = null
        if (chat.question.text.toString() == pendingText) submit()
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val granted = result[Manifest.permission.ACCESS_COARSE_LOCATION] == true || result[Manifest.permission.ACCESS_FINE_LOCATION] == true
        val suggestion = pending
        if (granted && suggestion != null) {
            applying = true
            chat.enableSuggestedPlugin(suggestion) { success ->
                applying = false
                if (success) {
                    sendDraft()
                } else {
                    message = "Open your AI profile settings to allow this tool."
                }
            }
        } else if (suggestion != null) {
            message = "Location permission was not granted. You can still send your message."
        }
    }
    fun use(suggestion: ChatPluginSuggestion) {
        if (suggestion.id == ToolPluginId.DEVICE_LOCATION &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
        ) {
            permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            return
        }
        applying = true
        chat.enableSuggestedPlugin(suggestion) { success ->
            applying = false
            if (success) {
                sendDraft()
            } else {
                message = "Open your AI profile settings to allow this tool."
            }
        }
    }
    pending?.let { suggestion ->
        val entry = suggestion.marketplace
        val installation = entry?.let { installations[it.id] }
        val busy = applying || entry?.id in marketState.downloadingIds || entry?.id in marketState.changingIds
        AlertDialog(
            onDismissRequest = { if (!busy) pending = null },
            title = { Text("Enable ${suggestion.name}?") },
            text = {
                Column(Modifier.fillMaxWidth().height(if (entry != null && installation != null && !installation.ready(entry)) 340.dp else 120.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (entry == null) "This request can use ${suggestion.name}. Enable it for the selected AI profile to continue." else "Set up ${suggestion.name} to use it for this request.")
                    if (entry != null && installation == null) Text("Install the verified package from ${dev.chungjungsoo.gptmobile.data.catalog.GitHubMarketplaceCatalog.SOURCE_REPOSITORY}. Provider usage limits or fees may apply.")
                    if (suggestion.id == ToolPluginId.DEVICE_LOCATION) Text("Android will ask for location access. Your profile’s sharing permissions still apply.")
                    if (entry != null && installation != null && !installation.ready(entry)) {
                        NativePluginSettings(entry, installation, marketplace, busy = busy, showEnableSwitch = false)
                    }
                    (message ?: entry?.let { marketState.errors[it.id] } ?: marketState.message)?.let { Text(it) }
                }
            },
            confirmButton = {
                Button(enabled = !busy && (entry == null || installation == null || installation.ready(entry) || entry.runtime != MarketplaceRuntime.NATIVE), onClick = {
                    when {
                        entry == null -> use(suggestion)
                        entry.runtime != MarketplaceRuntime.NATIVE -> openMarketplace = true
                        installation == null -> marketplace.download(entry)
                        !installation.ready(entry) -> Unit
                        !installation.enabled -> marketplace.setEnabled(entry, true)
                        else -> use(suggestion)
                    }
                }) {
                    Text(
                        when {
                            busy -> "Working…"
                            entry == null -> "Enable"
                            entry.runtime != MarketplaceRuntime.NATIVE -> "Open Marketplace"
                            installation == null -> "Install"
                            !installation.ready(entry) -> "Save required settings"
                            !installation.enabled -> "Enable"
                            else -> "Use in chat"
                        }
                    )
                }
            },
            dismissButton = {
                Column {
                    if (message != null) {
                        chat.pluginSuggestionProfileUid()?.let { uid ->
                            TextButton(onClick = {
                                pending = null
                                openProfileSettings(uid)
                            }) { Text("Profile settings") }
                        }
                    }
                    TextButton(enabled = !busy, onClick = ::sendDraft) { Text("Send anyway") }
                }
            }
        )
    }
    if (openMarketplace) {
        FadingDialog(onDismissRequest = { openMarketplace = false }, fullScreenScene = true, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
            MarketplaceSetupForChat(onClose = { openMarketplace = false })
        }
    }
    return {
        val privateChat = chat.pluginSuggestionsPrivate()
        val suggestion = if (privateChat) {
            null
        } else {
            ChatPluginSuggestions.find(chat.question.text.toString()).firstOrNull { candidate ->
                val entry = candidate.marketplace
                val installation = entry?.let { installations[it.id] }
                if (entry != null && (entry.runtime != MarketplaceRuntime.NATIVE || installation == null || !installation.ready(entry) || !installation.enabled)) {
                    true
                } else {
                    chat.needsSuggestedPlugin(candidate) ||
                        (
                            candidate.id == ToolPluginId.DEVICE_LOCATION &&
                                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
                                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
                            )
                }
            }
        }
        if (suggestion == null) {
            submit()
        } else {
            message = null
            pendingText = chat.question.text.toString()
            pending = suggestion
        }
    }
}

@Composable
private fun MarketplaceSetupForChat(onClose: () -> Unit) {
    val connections: ToolConnectionsViewModel = hiltViewModel()
    McpMarketplaceScreen(
        onNavigationClick = onClose,
        onOpenWebSearch = onClose,
        onOpenAmazon = onClose,
        onInstallPresetWithConfig = { preset, name, alias, endpoint, auth, credential, cleartext ->
            connections.saveConnection(
                existing = null,
                provider = ToolConnectionsViewModel.providers.first { it.type == ToolConnectionType.MCP },
                name = name,
                alias = alias,
                endpointUrl = endpoint,
                authType = auth,
                credential = credential,
                oauthClientId = "",
                allowCleartext = cleartext,
                clearCredential = false,
                marketplaceProviderId = preset.id
            )
        }
    )
}
