package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlSnapshot
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPlugin
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPluginCatalog
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPluginFailure
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPluginOutput
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPluginRequest
import dev.chungjungsoo.gptmobile.data.network.gateway.PLUGIN_INPUT_BYTES
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** This dialog is keyed to one owner and PC. Input and output never enter saved state. */
@Composable
internal fun GatewayPluginMarket(
    profile: PlatformV2,
    snapshot: GatewayControlSnapshot,
    model: GatewayControlViewModel,
    live: Boolean,
    dismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var catalog by remember { mutableStateOf<GatewayPluginCatalog?>(null) }
    var selected by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<String?>(null) }
    var input by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var category by remember { mutableStateOf<String?>(null) }
    var tab by remember { mutableStateOf("Explore") }
    var carried by remember { mutableStateOf<String?>(null) }
    val ready = live && !busy
    fun submit(request: GatewayPluginRequest?) {
        if (!live || busy) return
        busy = true
        notice = null
        result = null
        scope.launch {
            try {
                when (val reply = model.plugins(profile, snapshot, request)) {
                    is GatewayPluginOutput -> result = reply.output
                    is GatewayPluginCatalog -> {
                        catalog = reply
                        if (reply.plugins.none { it.id == selected }) selected = null
                        if (request?.action == "install_pack") {
                            tab = "Installed"
                            category = null
                            query = ""
                            notice = "Pack installed. Previously disabled tools stay off."
                        }
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: GatewayPluginFailure) {
                notice = failure.guidance
            } catch (_: Exception) {
                notice = "Couldn’t confirm the result. Check your connection and refresh before retrying."
            } finally {
                busy = false
            }
        }
    }
    LaunchedEffect(live) { if (live && catalog == null) submit(null) }
    fun back() {
        if (selected == null) {
            dismiss()
        } else if (!busy) {
            selected = null
            input = ""
            result = null
            notice = null
        }
    }
    Dialog(onDismissRequest = ::back, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val list = catalog
        val plugin = list?.plugins?.find { it.id == selected }
        BackHandler(enabled = plugin != null) { back() }
        Surface(Modifier.widthIn(max = 720.dp).fillMaxWidth().fillMaxHeight(0.96f), shape = RoundedCornerShape(24.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(plugin?.title ?: "Gateway plugins", style = MaterialTheme.typography.titleLarge)
                        Text(profile.name.take(100) + " · Gateway", style = MaterialTheme.typography.bodySmall)
                    }
                    IconButton(onClick = { submit(null) }, enabled = ready) { Icon(Icons.Rounded.Refresh, "Refresh plugins") }
                    IconButton(onClick = dismiss) { Icon(Icons.Rounded.Close, "Close marketplace") }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (!live) Text("Reconnect your Gateway to use these tools.", color = MaterialTheme.colorScheme.error)
                notice?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
                if (plugin != null) {
                    TextButton(onClick = ::back, enabled = !busy) { Text("Back to plugins") }
                    PluginWorkbench(plugin, ready, input, result, {
                        input = it
                        result = null
                        notice = null
                    }, ::submit) { output ->
                        carried = output
                        back()
                        query = ""
                        category = null
                        tab = "Installed"
                    }
                } else if (list != null) {
                    val installed = list.plugins.count { it.state != "available" }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("Explore", "Packs", "Installed").forEach { label ->
                            val count = when (label) {
                                "Explore" -> list.plugins.size
                                "Packs" -> list.packs.size
                                else -> installed
                            }
                            FilterChip(tab == label, {
                                tab = label
                                query = ""
                                category = null
                            }, { Text("$label · $count") }, enabled = !busy)
                        }
                    }
                    if (carried != null) {
                        TextButton(onClick = { carried = null }) { Text("Next tool will use your result · Clear") }
                    }
                    if (tab == "Packs") {
                        val index = remember(list) { list.plugins.associateBy { it.id } }
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            item { Text("Add a collection in one tap. Plugins you turned off will stay off.") }
                            items(list.packs, key = { it.id }) { pack ->
                                val entries = pack.plugins.map(index::getValue)
                                val count = entries.count { it.state == "available" }
                                OutlinedCard(Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(pack.title, style = MaterialTheme.typography.titleMedium)
                                        Text(pack.description)
                                        Text(entries.joinToString(" · ") { it.title }, style = MaterialTheme.typography.bodySmall)
                                        OutlinedButton({ submit(GatewayPluginRequest("install_pack", pack.id)) }, enabled = ready && count > 0) {
                                            Text(if (count > 0) "Install $count" else "Installed")
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        OutlinedTextField(query, { query = it.take(100) }, Modifier.fillMaxWidth().testTag("gateway_plugin_search"), label = { Text("Find a tool") }, singleLine = true)
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(category == null, { category = null }, { Text("All") })
                            list.plugins.map { it.category }.distinct().sorted().forEach { name ->
                                FilterChip(category == name, { category = name }, { Text(name) })
                            }
                        }
                        val matches = remember(list, query, category, tab) { list.filter(query, category, tab == "Installed") }
                        if (matches.isEmpty()) {
                            Text(if (tab == "Installed" && installed == 0) "Try Quick start in Packs to install your first tools." else "No matches. Try another category or a shorter search.")
                        }
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(matches, key = { it.id }) { item ->
                                OutlinedCard(
                                    onClick = {
                                        selected = item.id
                                        input = carried ?: item.example
                                        carried = null
                                        notice = null
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    enabled = !busy
                                ) {
                                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(item.category + " · " + item.state.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                        Text(item.title, style = MaterialTheme.typography.titleMedium)
                                        Text(item.description, style = MaterialTheme.typography.bodyMedium)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PluginWorkbench(
    plugin: GatewayPlugin,
    ready: Boolean,
    input: String,
    result: String?,
    edit: (String) -> Unit,
    submit: (GatewayPluginRequest) -> Unit,
    carry: (String) -> Unit
) {
    val enabled = plugin.state == "enabled"
    val installed = plugin.state != "available"
    val publicConnection = plugin.id.startsWith("paired.")
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(plugin.description)
        if (publicConnection) {
            Text(
                "The example lists operations on your PC. A lookup sends your input to the provider over the internet.",
                style = MaterialTheme.typography.bodySmall
            )
        }
        val guidance = when {
            plugin.managedBy != null -> "Android manages this plugin. Changing its state here ends automatic management."
            publicConnection && !installed -> "New connections start disabled. Choose Enable after installation to use this plugin."
            else -> "Changes apply to this Gateway and its paired devices."
        }
        Text(guidance, style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val action = if (!installed) {
                "install"
            } else if (enabled) {
                "disable"
            } else {
                "enable"
            }
            OutlinedButton({ submit(GatewayPluginRequest(action, plugin.id)) }, enabled = ready) {
                Text(action.replaceFirstChar { it.uppercase() })
            }
            if (installed) {
                TextButton({ submit(GatewayPluginRequest("remove", plugin.id)) }, enabled = ready) { Text("Remove") }
            }
        }
        val size = input.toByteArray().size
        OutlinedTextField(
            input,
            { if (it.length <= PLUGIN_INPUT_BYTES * 2) edit(it) },
            modifier = Modifier.fillMaxWidth(),
            enabled = ready,
            label = { Text(if (publicConnection) "Input (JSON)" else "Input") },
            minLines = 2,
            maxLines = 8,
            isError = size > PLUGIN_INPUT_BYTES,
            supportingText = { Text("$size / $PLUGIN_INPUT_BYTES bytes") }
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button({ submit(GatewayPluginRequest("run", plugin.id, input)) }, enabled = ready && enabled && input.isNotBlank() && size <= PLUGIN_INPUT_BYTES) {
                Text(
                    when {
                        !publicConnection -> "Run on PC"
                        input == plugin.example -> "List operations"
                        else -> "Run via Gateway"
                    }
                )
            }
            TextButton({ edit(plugin.example) }, enabled = ready) { Text("Use example") }
        }
        if (result != null) {
            Text("Result", style = MaterialTheme.typography.titleMedium)
            SelectionContainer { Text(result.ifEmpty { "Empty result" }) }
            if (result.isNotBlank() && result.toByteArray().size <= PLUGIN_INPUT_BYTES) {
                OutlinedButton({ carry(result) }) { Text("Use in another tool") }
            }
        }
    }
}
