package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlSnapshot
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPlugin
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPluginCatalog
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPluginFailure
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPluginOutput
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPluginRequest
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPluginResponse
import dev.chungjungsoo.gptmobile.data.network.gateway.PLUGIN_INPUT_BYTES
import dev.chungjungsoo.gptmobile.data.network.gateway.offersInstallAndEnable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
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
    GatewayPluginBrowser(profile.name, snapshot.offersInstallAndEnable, live, dismiss) {
        model.plugins(profile, snapshot, it)
    }
}

// Kept only for the lifetime of this owner's dialog. Tab changes and tool launches
// should preserve filters and list position without persisting private search terms.
private class GatewayMarketTabState {
    val position = LazyListState()
    var query by mutableStateOf("")
        private set
    var category by mutableStateOf<String?>(null)
        private set

    fun filter(text: String = query, group: String? = category) {
        query = text.take(100)
        category = group
        position.requestScrollToItem(0)
    }
}

@Composable
internal fun GatewayPluginBrowser(
    name: String,
    instant: Boolean,
    live: Boolean,
    dismiss: () -> Unit,
    exchange: suspend (GatewayPluginRequest?) -> GatewayPluginResponse
) {
    val scope = rememberCoroutineScope()
    val latestExchange by rememberUpdatedState(exchange)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var catalog by remember { mutableStateOf<GatewayPluginCatalog?>(null) }
    var selected by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<String?>(null) }
    var input by remember { mutableStateOf("") }
    var lastTool by remember { mutableStateOf<String?>(null) }
    val pages = remember { listOf("Explore", "Packs", "Installed").associateWith { GatewayMarketTabState() } }
    var tab by remember { mutableStateOf("Explore") }
    val page = pages.getValue(tab)
    var expandedPack by remember { mutableStateOf<String?>(null) }
    var carried by remember { mutableStateOf<String?>(null) }
    var needsRead by remember { mutableStateOf(true) }
    var revision by remember { mutableLongStateOf(0L) }
    val ready = live && !busy && !needsRead
    fun accept(reply: GatewayPluginCatalog) {
        val previous = catalog?.plugins?.find { it.id == lastTool }
        val current = reply.plugins.find { it.id == lastTool }
        catalog = reply
        needsRead = false
        if (current != previous || current?.state != "enabled") {
            result = null
            carried = null
        }
        if (current == null) {
            selected = null
            lastTool = null
            input = ""
        } else if (previous?.state == "enabled" && current.state != "enabled") {
            input = current.example
        }
    }
    fun submit(request: GatewayPluginRequest?) {
        if (!live || busy || request != null && needsRead) return
        revision++
        val started = revision
        busy = true
        notice = null
        if (request?.action == "run") result = null
        scope.launch {
            try {
                val reply = latestExchange(request)
                if (started != revision) return@launch
                when (reply) {
                    is GatewayPluginOutput -> result = reply.output
                    is GatewayPluginCatalog -> {
                        accept(reply)
                        if (request?.action == "install" || request?.action == "install_enable") {
                            val item = reply.plugins.single { it.id == request.id }
                            notice = when {
                                item.state == "enabled" -> "${item.title} is ready on this PC."
                                item.publicConnection -> "Installed. Open the plugin and choose Enable to use it."
                                else -> "Already installed. Your previous choice to keep it off was preserved."
                            }
                        } else if (request?.action == "remove" && reply.plugins.any { it.id == request.id && it.skipAutoInstall }) {
                            notice = "Removed from this PC. Automatic sync won’t reinstall it."
                        } else if (request?.action == "install_pack") {
                            expandedPack = request.id
                            notice = "Pack installed. Choose a tool below. Disabled tools stay off."
                        }
                    }
                }
            } catch (error: Exception) {
                // A transport timeout can cancel its child while the screen itself remains active.
                currentCoroutineContext().ensureActive()
                if (started != revision) return@launch
                val failure = error as? GatewayPluginFailure
                needsRead = failure?.requiresRefresh ?: true
                notice = failure?.guidance ?: "Couldn’t confirm the result. Refresh to check the PC before trying again."
            } finally {
                busy = false
            }
        }
    }
    // Foreground, reconnect and changes made on the desktop only trigger reads. A late read
    // cannot overwrite a newer action. Keep workbench input and output private and in memory.
    LaunchedEffect(live, lifecycle) {
        needsRead = true
        if (!live) {
            revision++
            return@LaunchedEffect
        }
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // A reply started before reconnect may describe an earlier state of the PC.
            revision++
            needsRead = true
            while (isActive) {
                if (busy) {
                    delay(250L)
                    continue
                }
                val before = revision
                try {
                    val latest = latestExchange(null) as GatewayPluginCatalog
                    if (before == revision) {
                        if (needsRead || latest != catalog) notice = null
                        accept(latest)
                    }
                } catch (error: Exception) {
                    currentCoroutineContext().ensureActive()
                    if (before == revision) {
                        needsRead = true
                        notice = (error as? GatewayPluginFailure)?.guidance ?: "Couldn’t check this PC. Reconnect or refresh."
                    }
                }
                delay(20_000L)
            }
        }
    }
    fun back() {
        if (selected == null) {
            dismiss()
        } else if (!busy) {
            selected = null
            if (!needsRead) notice = null
        }
    }
    fun open(item: GatewayPlugin) {
        if (busy) return
        if (lastTool != item.id || carried != null) {
            input = carried ?: item.example
            result = null
        }
        selected = item.id
        lastTool = item.id
        carried = null
        if (!needsRead) notice = null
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
                        val count = list?.plugins?.count { it.state == "enabled" }
                        Text(
                            name.take(100) + if (count != null && ready) " · $count ready" else " · Gateway",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(onClick = { submit(null) }, enabled = live && !busy) { Icon(Icons.Rounded.Refresh, "Refresh plugins") }
                    IconButton(onClick = dismiss) { Icon(Icons.Rounded.Close, "Close marketplace") }
                }
                if (busy || live && catalog == null && notice == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (!live) Text("Reconnect your Gateway to use these tools.", color = MaterialTheme.colorScheme.error)
                notice?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = if (needsRead) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                }
                if (plugin != null) {
                    TextButton(onClick = ::back, enabled = !busy) { Text("Back to plugins") }
                    PluginWorkbench(plugin, instant, ready, input, result, {
                        input = it
                        result = null
                        notice = null
                    }, ::submit) { output ->
                        carried = output
                        back()
                        tab = "Installed"
                        pages.getValue(tab).filter("", null)
                    }
                } else if (list != null) {
                    val installed = list.plugins.count { it.state != "available" }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        pages.keys.forEach { label ->
                            val count = when (label) {
                                "Explore" -> list.plugins.size
                                "Packs" -> list.packs.size
                                else -> installed
                            }
                            FilterChip(tab == label, { tab = label }, { Text("$label · $count") }, enabled = !busy)
                        }
                    }
                    if (carried != null) {
                        TextButton(onClick = { carried = null }) { Text("Next tool will use your result · Clear") }
                    }
                    OutlinedTextField(
                        page.query,
                        { page.filter(text = it) },
                        Modifier.fillMaxWidth().testTag("gateway_plugin_search"),
                        label = { Text(if (tab == "Packs") "Find a pack or included tool" else "Find a tool") },
                        leadingIcon = { Icon(Icons.Rounded.Search, null) },
                        trailingIcon = if (page.query.isNotEmpty()) {
                            { IconButton(onClick = { page.filter(text = "") }) { Icon(Icons.Rounded.Close, "Clear search") } }
                        } else {
                            null
                        },
                        singleLine = true
                    )
                    if (tab == "Packs") {
                        val index = remember(list) { list.plugins.associateBy { it.id } }
                        val packs = remember(list, page.query) {
                            val words = page.query.trim().split(Regex("\\s+"))
                            list.packs.filter { pack ->
                                val fields = listOf(pack.id, pack.title, pack.description) + pack.plugins.flatMap { listOf(it, index.getValue(it).title) }
                                words.all { term -> fields.any { it.contains(term, ignoreCase = true) } }
                            }
                        }
                        if (packs.isEmpty()) Text("No packs found. Try a tool name or a shorter search.")
                        LazyColumn(state = page.position, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            item { Text("Add a collection in one tap. Plugins you turned off will stay off.") }
                            items(packs, key = { it.id }) { pack ->
                                val entries = pack.plugins.map(index::getValue)
                                val count = entries.count { it.state == "available" }
                                val expanded = expandedPack == pack.id
                                OutlinedCard(Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(pack.title, style = MaterialTheme.typography.titleMedium)
                                        Text(pack.description)
                                        if (!expanded) Text(entries.joinToString(" · ") { it.title }, style = MaterialTheme.typography.bodySmall)
                                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            if (count > 0) {
                                                OutlinedButton({ submit(GatewayPluginRequest("install_pack", pack.id)) }, enabled = ready) {
                                                    Text("Install $count")
                                                }
                                            }
                                            TextButton({ expandedPack = if (expanded) null else pack.id }) {
                                                Text(if (expanded) "Hide tools" else "Show tools · ${entries.size}")
                                            }
                                        }
                                        if (expanded) {
                                            entries.forEach { member ->
                                                TextButton(
                                                    { open(member) },
                                                    enabled = !busy,
                                                    modifier = Modifier.fillMaxWidth().testTag("gateway_pack_${pack.id}_${member.id}")
                                                ) {
                                                    Text(member.title, Modifier.weight(1f))
                                                    Text(
                                                        when {
                                                            !live || needsRead -> "Details"
                                                            member.state == "enabled" -> "Open"
                                                            member.state == "disabled" -> "Off"
                                                            else -> "Preview"
                                                        },
                                                        style = MaterialTheme.typography.labelMedium
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(page.category == null, { page.filter(group = null) }, { Text("All") })
                            list.plugins.map { it.category }.distinct().sorted().forEach { name ->
                                FilterChip(page.category == name, { page.filter(group = name) }, { Text(name) })
                            }
                        }
                        val matches = remember(list, page.query, page.category, tab) { list.filter(page.query, page.category, tab == "Installed") }
                        if (matches.isEmpty()) {
                            if (tab == "Installed" && installed == 0) {
                                TextButton({ tab = "Packs" }) { Text("Browse starter packs") }
                            } else {
                                TextButton({ page.filter("", null) }) { Text("No matches · Clear filters") }
                            }
                        }
                        LazyColumn(state = page.position, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(matches, key = { it.id }) { item ->
                                PluginCard(item, instant, live && !needsRead, !busy, ::submit) { open(item) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PluginCard(
    item: GatewayPlugin,
    instant: Boolean,
    current: Boolean,
    canOpen: Boolean,
    submit: (GatewayPluginRequest) -> Unit,
    open: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val enabled = current && item.state == "enabled"
    val tint by animateColorAsState(if (enabled) colors.primary else colors.onSurfaceVariant, label = "Plugin state")
    OutlinedCard(onClick = open, modifier = Modifier.fillMaxWidth(), enabled = canOpen) {
        Column(
            Modifier.animateContentSize().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(shape = RoundedCornerShape(12.dp), color = tint.copy(alpha = 0.1f)) {
                    Icon(
                        if (item.publicConnection) Icons.Rounded.Public else Icons.Rounded.Computer,
                        contentDescription = null,
                        modifier = Modifier.padding(10.dp).size(20.dp),
                        tint = tint
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(item.category, style = MaterialTheme.typography.labelMedium, color = tint)
                    Text(item.title, style = MaterialTheme.typography.titleMedium)
                }
            }
            Text(item.description, style = MaterialTheme.typography.bodyMedium)
            if (item.publicConnection && instant && item.state == "available") {
                Text(
                    "Automatic sync can link this to an approved phone plugin. Removing the linked plugin on your phone also removes it from this PC.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (enabled) Icon(Icons.Rounded.CheckCircle, null, Modifier.size(16.dp), tint = tint)
                Text(
                    when {
                        !current -> "Last seen · ${item.state}"
                        enabled -> "Ready on PC"
                        item.state == "disabled" -> "Installed · Off"
                        item.skipAutoInstall -> "Removed · Auto-install off"
                        item.publicConnection -> "Online service"
                        else -> "Works offline"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = tint,
                    modifier = Modifier.weight(1f)
                )
                if (item.state == "available") {
                    Button(
                        { submit(GatewayPluginRequest(item.installAction(instant), item.id)) },
                        enabled = current && canOpen,
                        modifier = Modifier.testTag("gateway_install_${item.id}")
                    ) {
                        Text(if (item.publicConnection && instant) "Install & enable" else "Install")
                    }
                } else {
                    TextButton(open, enabled = canOpen, modifier = Modifier.testTag("gateway_open_${item.id}")) {
                        Text(if (enabled) "Open" else "Manage")
                    }
                }
            }
        }
    }
}

@Composable
private fun PluginWorkbench(
    plugin: GatewayPlugin,
    instant: Boolean,
    ready: Boolean,
    input: String,
    result: String?,
    edit: (String) -> Unit,
    submit: (GatewayPluginRequest) -> Unit,
    carry: (String) -> Unit
) {
    val enabled = plugin.state == "enabled"
    val installed = plugin.state != "available"
    val publicConnection = plugin.publicConnection
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(plugin.description)
        if (publicConnection) {
            Text(
                "The example lists operations on your PC. A lookup sends your input to the provider over the internet.",
                style = MaterialTheme.typography.bodySmall
            )
        }
        val guidance = when {
            plugin.skipAutoInstall && instant -> "Automatic sync won’t reinstall this plugin. Choose Install & enable to reconnect an approved phone plugin, or Install only to keep it off."
            plugin.managedBy != null -> "Android manages this plugin. Removing it on the phone removes it here too. A manual change here ends automatic management."
            plugin.canLink || publicConnection && !installed && instant ->
                "Paired owners can run this plugin. Chat needs profile access. If automatic sync links it, removing the phone plugin also removes it from the PC."
            publicConnection && !installed -> "This Gateway supports install only. Choose Enable after installation to use this plugin."
            publicConnection && instant -> "This connection is managed on the PC. To link an approved phone plugin, remove this connection and choose Install & enable."
            else -> "Changes apply to this Gateway and its paired devices."
        }
        Text(guidance, style = MaterialTheme.typography.bodySmall)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val action = if (!installed) {
                plugin.installAction(instant)
            } else if (enabled) {
                "disable"
            } else {
                "enable"
            }
            OutlinedButton({ submit(GatewayPluginRequest(action, plugin.id)) }, enabled = ready) {
                Text(if (action == "install_enable") "Install & enable" else action.replaceFirstChar { it.uppercase() })
            }
            if (action == "install_enable") {
                TextButton({ submit(GatewayPluginRequest("install", plugin.id)) }, enabled = ready) { Text("Install only") }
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
        if (result != null && enabled) {
            Text("Result", style = MaterialTheme.typography.titleMedium)
            SelectionContainer { Text(result.ifEmpty { "Empty result" }) }
            if (result.isNotBlank() && result.toByteArray().size <= PLUGIN_INPUT_BYTES) {
                OutlinedButton({ carry(result) }, enabled = ready) { Text("Use in another tool") }
            }
        }
    }
}
