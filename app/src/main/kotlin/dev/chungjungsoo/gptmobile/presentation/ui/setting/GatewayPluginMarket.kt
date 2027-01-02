package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Calculate
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.DataObject
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.ViewInAr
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayCatalogSearch
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlSnapshot
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPlugin
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPluginCatalog
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPluginFailure
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPluginOutput
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPluginRequest
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPluginResponse
import dev.chungjungsoo.gptmobile.data.network.gateway.PLUGIN_INPUT_BYTES
import dev.chungjungsoo.gptmobile.data.network.gateway.offersInstallAndEnable
import dev.chungjungsoo.gptmobile.data.sharing.INCOMING_SHARE_TEXT_LIMIT
import dev.chungjungsoo.gptmobile.presentation.ui.main.ShareIncomingActivity
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** This dialog is keyed to one owner and PC. Input and output never enter saved state. */
@Composable
internal fun GatewayPluginMarket(
    profile: PlatformV2,
    snapshot: GatewayControlSnapshot,
    model: GatewayControlViewModel,
    live: Boolean,
    dismiss: () -> Unit
) {
    GatewayPluginBrowser(profile.name, snapshot.offersInstallAndEnable, live, dismiss, model::onGatewayPluginOffer) {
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

private const val GATEWAY_LIST_OPERATIONS = """{"action":"list"}"""

private data class GatewaySearchFields(
    val spec: GatewayCatalogSearch,
    val query: String = "",
    val latitude: String = "",
    val longitude: String = ""
) {
    fun coordinate(text: String, bound: Int) = text.trim().toDoubleOrNull()?.takeIf { it.isFinite() && it >= -bound && it <= bound }

    val validQuery: Boolean
        get() = query.isNotBlank() &&
            query.length <= spec.limit &&
            query.none { it.code < 32 } &&
            (spec.limit != 100 || query.trim().lowercase().length <= spec.limit)

    fun command(): String? {
        if (!spec.valid()) return null
        val arguments = if (spec.mode == "query") {
            if (!validQuery) return null
            buildJsonObject { put("query", query.trim()) }
        } else {
            val lat = coordinate(latitude, 90) ?: return null
            val lon = coordinate(longitude, 180) ?: return null
            buildJsonObject {
                put("latitude", lat)
                put("longitude", lon)
            }
        }
        return buildJsonObject {
            put("name", spec.operation)
            put("arguments", arguments)
        }.toString()
    }
}

private data class GatewayWorkbenchResult(
    val text: String,
    val failed: Boolean = false,
    val sample: JsonObject? = null,
    val summary: String? = null,
    val legacyFields: GatewaySearchFields? = null,
    val raw: Boolean = false
) {
    val visible: String get() = if (raw) text else summary ?: text
}

private fun String.gatewayResultObject(): JsonObject? = try {
    Json.parseToJsonElement(this) as? JsonObject
} catch (_: IllegalArgumentException) {
    null
}

// Keep attribution, coverage and all primitive fields. The complete wire reply stays available.
private fun JsonObject.catalogSummary(provider: String, failed: Boolean): String? {
    fun JsonObject.field(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    val block = (get("content") as? JsonArray)?.singleOrNull() as? JsonObject ?: return null
    if (block.field("type") != "text") return null
    val text = block.field("text") ?: return null
    if (failed) return text
    val evidence = text.gatewayResultObject() ?: return null
    val rows = (evidence["data"] as? JsonObject)?.get("results") as? JsonArray ?: return null
    if (evidence.field("provider") != provider || rows.size > 10) return null
    val lines = mutableListOf(provider, evidence.field("attribution"), evidence.field("coverage"))
    if (rows.isEmpty()) lines += "No matches. Try a different search."
    for (record in rows) {
        val row = record as? JsonObject ?: return null
        if (row.field("id") == null) return null
        val label = listOf("title", "name", "label").firstOrNull { row.field(it) != null } ?: "id"
        lines += "\n${row.field(label)}"
        for (key in row.keys) {
            if (key != label && key != "url") row.field(key)?.let { lines += "$key · $it" }
        }
        lines += row.field("url") ?: return null
    }
    if (evidence["truncated"] == JsonPrimitive(true)) lines += evidence.field("continuation") ?: "Some results were omitted."
    lines += evidence.field("source")
    lines += evidence.field("retrievedAt")
    return lines.filterNotNull().joinToString("\n")
}

// An operation example must come from an explicit local listing, never from live provider content.
private fun GatewayPluginOutput.workbenchResult(localListing: Boolean, provider: String): GatewayWorkbenchResult {
    if (!id.startsWith("paired.")) return GatewayWorkbenchResult(output)
    val data = output.gatewayResultObject() ?: return GatewayWorkbenchResult(output)
    val failed = data["isError"] == JsonPrimitive(true)
    if (failed || !localListing) {
        return GatewayWorkbenchResult(output, failed, summary = data.catalogSummary(provider, failed))
    }
    val example = data["example"] as? JsonObject
    val name = example?.get("name") as? JsonPrimitive
    val operations = data["operations"] as? JsonArray
    val sample = example?.takeIf {
        name?.isString == true &&
            name.content.isNotBlank() &&
            operations?.contains(name) == true &&
            it.keys.all { key -> key == "name" || key == "arguments" } &&
            ("arguments" !in it || it["arguments"] is JsonObject) &&
            it.toString().toByteArray().size <= PLUGIN_INPUT_BYTES
    }
    return GatewayWorkbenchResult(output, sample = sample, legacyFields = sample?.let { data.legacyFields(it) })
}

// Older Gateways return the search schema only after List operations.
private fun JsonObject.legacyFields(sample: JsonObject): GatewaySearchFields? {
    val operation = (sample["name"] as? JsonPrimitive)?.content ?: return null
    val args = sample["arguments"] as? JsonObject ?: return null
    val tool = (get("tools") as? JsonArray)?.singleOrNull() as? JsonObject ?: return null
    if (tool["name"] != sample["name"]) return null
    val schema = tool["inputSchema"] as? JsonObject ?: return null
    val properties = schema["properties"] as? JsonObject ?: return null
    val required = schema["required"] as? JsonArray ?: return null
    if (schema["type"] != JsonPrimitive("object") ||
        schema["additionalProperties"] != JsonPrimitive(false) ||
        properties.keys != args.keys ||
        required.toSet() != args.keys.map(::JsonPrimitive).toSet()
    ) {
        return null
    }
    val spec = when (properties.keys) {
        setOf("query") -> {
            val field = properties["query"] as? JsonObject ?: return null
            if (field["type"] != JsonPrimitive("string")) return null
            GatewayCatalogSearch(operation, "query", (field["maxLength"] as? JsonPrimitive)?.intOrNull ?: return null)
        }
        setOf("latitude", "longitude") -> {
            if (properties.values.any { (it as? JsonObject)?.get("type") != JsonPrimitive("number") }) return null
            GatewayCatalogSearch(operation, "coordinates", 0)
        }
        else -> return null
    }
    return spec.takeIf { it.valid() }?.let { GatewaySearchFields(it) }
}

@Composable
internal fun GatewayPluginBrowser(
    name: String,
    instant: Boolean,
    live: Boolean,
    dismiss: () -> Unit,
    onNewOffer: () -> Unit = {},
    embedded: Boolean = false,
    exchange: suspend (GatewayPluginRequest?) -> GatewayPluginResponse
) {
    val scope = rememberCoroutineScope()
    val latestExchange by rememberUpdatedState(exchange)
    val notifyOffer by rememberUpdatedState(onNewOffer)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var catalog by remember { mutableStateOf<GatewayPluginCatalog?>(null) }
    var selected by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<GatewayWorkbenchResult?>(null) }
    var fields by remember { mutableStateOf<GatewaySearchFields?>(null) }
    var advanced by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    var lastTool by remember { mutableStateOf<String?>(null) }
    val pages = remember { listOf("Explore", "Packs", "Installed").associateWith { GatewayMarketTabState() } }
    var tab by remember { mutableStateOf("Explore") }
    val page = pages.getValue(tab)
    var expandedPack by remember { mutableStateOf<String?>(null) }
    var choosingDestination by remember { mutableStateOf(false) }
    var needsRead by remember { mutableStateOf(true) }
    var revision by remember { mutableLongStateOf(0L) }
    // Reconcile a missing receipt against the next owner-checked listing. Never retain a run or its input.
    var pendingChange by remember { mutableStateOf<GatewayPluginRequest?>(null) }
    val ready = live && !busy && !needsRead
    fun accept(reply: GatewayPluginCatalog, syncRequested: Boolean = false) {
        // A desktop offer can also arrive in an unrelated install receipt. Only
        // install_enable has already requested a sync before delivering its reply.
        if (!syncRequested && instant && reply != catalog) {
            val offers = catalog?.plugins.orEmpty().filter { it.canLink }.mapTo(mutableSetOf()) { it.id }
            if (reply.plugins.any { it.canLink && it.id !in offers }) notifyOffer()
        }
        // No other catalog is accepted while a change is pending, even across reconnects.
        val before = catalog
        val previous = before?.plugins?.find { it.id == lastTool }
        val current = reply.plugins.find { it.id == lastTool }
        catalog = reply
        needsRead = false
        if (current != previous || current?.state != "enabled") {
            result = null
            choosingDestination = false
            fields = current?.quickSearch?.let { GatewaySearchFields(it) }
            advanced = false
        }
        if (current == null) {
            selected = null
            lastTool = null
            input = ""
        } else if (previous?.state == "enabled" && previous != current) {
            input = current.example
        }
        val change = pendingChange ?: return
        pendingChange = null
        if (change.action == "install_pack") {
            val pack = reply.packs.singleOrNull { it.id == change.id }
            val requested = before?.packs?.singleOrNull { it.id == change.id }?.plugins?.toSet()
            val disabled = before?.plugins.orEmpty().filter { it.state == "disabled" }.mapTo(mutableSetOf()) { it.id }
            val states = reply.plugins.associate { it.id to it.state }
            val matches = requested?.all { id -> states[id] == (if (id in disabled) "disabled" else "enabled") } == true
            if (pack != null && pack.plugins.toSet() == requested && matches) {
                expandedPack = pack.id
                notice = "Pack installed. Choose a tool below. Disabled tools stay off."
            } else {
                notice = "The PC couldn’t confirm the complete pack. Review its tools before trying again."
            }
            return
        }
        val item = reply.plugins.singleOrNull { it.id == change.id }
        notice = when {
            item == null -> "This plugin is no longer in the PC catalog."
            item.skipAutoInstall -> "Removed from this PC. Automatic sync won’t reinstall it."
            item.state == "available" -> "${item.title} is not installed on this PC."
            item.state == "enabled" -> "${item.title} is ready on this PC."
            change.action == "install" && item.publicConnection -> "Installed. Open the plugin and choose Enable to use it."
            else -> "${item.title} is installed and turned off on this PC."
        }
    }
    fun submit(request: GatewayPluginRequest?) {
        if (!live || busy || request != null && needsRead) return
        revision++
        val started = revision
        val localListing = (advanced || fields == null) && input == GATEWAY_LIST_OPERATIONS
        busy = true
        notice = null
        if (request?.action == "run") {
            result = null
        } else if (request != null) {
            pendingChange = request
        }
        scope.launch {
            try {
                val reply = latestExchange(request)
                if (started != revision) return@launch
                when (reply) {
                    is GatewayPluginOutput -> {
                        check(request?.action == "run" && request.id == selected && reply.id == selected && reply.version == 1)
                        val owner = catalog?.plugins?.single { it.id == selected && it.state == "enabled" } ?: return@launch
                        val output = reply.workbenchResult(localListing, owner.title)
                        result = output
                        if (fields == null && localListing) fields = output.legacyFields
                    }
                    is GatewayPluginCatalog -> accept(reply, syncRequested = request?.action == "install_enable")
                }
            } catch (error: Exception) {
                // A transport timeout can cancel its child while the screen itself remains active.
                currentCoroutineContext().ensureActive()
                if (started != revision) return@launch
                val failure = error as? GatewayPluginFailure
                // A failed read cannot settle an earlier write. Keep the change until a listing arrives.
                if (request != null && failure != null && !failure.uncertainWrite) pendingChange = null
                needsRead = pendingChange != null || failure?.requiresRefresh != false
                notice = failure?.guidance ?: "Couldn’t confirm the result. Refresh to check the PC before trying again."
                if (request != null && pendingChange != null) {
                    notice = "Checking the change on your PC…"
                    // One read only. A manual refresh, reconnect or foreground read supersedes it.
                    scope.launch {
                        delay(1_500L)
                        if (started == revision && needsRead && !busy && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                            submit(null)
                        }
                    }
                }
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
            notice = null
            return@LaunchedEffect
        }
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // A reply started before reconnect may describe an earlier state of the PC.
            revision++
            needsRead = true
            notice = null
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
        if (choosingDestination) {
            choosingDestination = false
        } else if (selected == null) {
            dismiss()
        } else if (!busy) {
            selected = null
            if (!needsRead) notice = null
        }
    }
    fun open(item: GatewayPlugin, fromResult: String? = null) {
        if (busy) return
        if (lastTool != item.id || fromResult != null) {
            input = fromResult ?: item.example
            fields = item.quickSearch?.let { GatewaySearchFields(it) }
            advanced = false
            result = null
        }
        selected = item.id
        lastTool = item.id
        choosingDestination = false
        if (!needsRead) notice = null
    }
    PluginMarketFrame(embedded, ::back) {
        val list = catalog
        val plugin = list?.plugins?.find { it.id == selected }
        BackHandler(enabled = plugin != null) { back() }
        Surface(Modifier.widthIn(max = 720.dp).fillMaxWidth().fillMaxHeight(if (embedded) 1f else 0.96f), shape = RoundedCornerShape(24.dp)) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = if (embedded) 4.dp else 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val roomForBack = maxWidth >= 520.dp

                    @Composable
                    fun BackAction() {
                        if (plugin != null) {
                            TextButton(onClick = ::back, enabled = !busy) {
                                Text(if (choosingDestination) "Cancel transfer" else "Back to plugins")
                            }
                        }
                    }
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(plugin?.title ?: "Gateway plugins", style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                val count = list?.plugins?.count { it.state == "enabled" }
                                Text(
                                    name.take(100) + if (count != null && ready) " · $count ready" else " · Gateway",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            if (roomForBack) BackAction()
                            IconButton(onClick = { submit(null) }, enabled = live && !busy) { Icon(Icons.Rounded.Refresh, "Refresh plugins") }
                            if (!embedded) IconButton(onClick = dismiss) { Icon(Icons.Rounded.Close, "Close marketplace") }
                        }
                        if (!roomForBack) BackAction()
                    }
                }
                if (busy || live && catalog == null && notice == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (!live) Text("Reconnect your Gateway to use these tools.", color = MaterialTheme.colorScheme.error)
                if (live) {
                    notice?.let {
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = if (needsRead) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                    }
                }
                if (choosingDestination && plugin != null) {
                    Text("Choose another enabled offline tool. Review your result before running it.")
                    var query by remember { mutableStateOf("") }
                    OutlinedTextField(query, { query = it.take(100) }, Modifier.fillMaxWidth(), label = { Text("Find a destination") }, singleLine = true)
                    val targets = list.filter(query, null, true).filter { it.state == "enabled" && !it.publicConnection && it.id != plugin.id }
                    if (targets.isEmpty()) Text(if (query.isBlank()) "Install or enable another offline tool first." else "No matching offline tools.")
                    LazyColumn {
                        items(targets, key = { it.id }) { target ->
                            TextButton(
                                onClick = {
                                    val current = catalog?.plugins?.singleOrNull { it.id == target.id }
                                    if (choosingDestination && ready && current == target) result?.let { open(target, it.visible) }
                                },
                                enabled = ready,
                                modifier = Modifier.fillMaxWidth()
                            ) { Text(target.title) }
                        }
                    }
                } else if (plugin != null) {
                    PluginWorkbench(plugin, instant, ready, input, result, fields, advanced, edit = {
                        input = it
                        result = null
                        notice = null
                    }, update = {
                        if (it != fields) input = it.command() ?: plugin.example
                        fields = it
                        result = null
                        notice = null
                    }, advancedMode = { advanced = it }, toggleResult = {
                        result = result?.let { it.copy(raw = !it.raw) }
                    }, submit = ::submit) {
                        choosingDestination = true
                    }
                } else if (list != null) {
                    val installed = list.plugins.count { it.state != "available" }

                    @Composable
                    fun Controls() {
                        val colors = MaterialTheme.colorScheme
                        Surface(color = colors.surfaceContainerHigh, shape = RoundedCornerShape(16.dp)) {
                            Row(Modifier.fillMaxWidth().padding(3.dp)) {
                                pages.keys.forEach { label ->
                                    val count = when (label) {
                                        "Explore" -> list.plugins.size
                                        "Packs" -> list.packs.size
                                        else -> installed
                                    }
                                    val active = tab == label
                                    val fill by animateColorAsState(
                                        if (active) colors.primary else colors.surfaceContainerHigh,
                                        label = "Marketplace section"
                                    )
                                    Surface(
                                        selected = active,
                                        onClick = { tab = label },
                                        modifier = Modifier.weight(1f),
                                        color = fill,
                                        enabled = !busy,
                                        contentColor = if (active) colors.onPrimary else colors.onSurfaceVariant,
                                        shape = RoundedCornerShape(13.dp)
                                    ) {
                                        Text("$label · $count", Modifier.padding(vertical = 12.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge)
                                    }
                                }
                            }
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
                        if (tab != "Packs") {
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(page.category == null, { page.filter(group = null) }, { Text("All") })
                                list.plugins.map { it.category }.distinct().sorted().forEach { name ->
                                    FilterChip(page.category == name, { page.filter(group = name) }, { Text(name) })
                                }
                            }
                        }
                    }
                    GatewayCatalogLayout(controls = { Controls() }) {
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
}

@Composable
private fun PluginMarketFrame(embedded: Boolean, dismiss: () -> Unit, content: @Composable () -> Unit) {
    if (embedded) {
        content()
    } else {
        Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false), content = content)
    }
}

// Keep the results usable on rotated phones, in split screen and above a visible keyboard.
@Composable
private fun GatewayCatalogLayout(controls: @Composable () -> Unit, results: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = Arrangement.spacedBy(6.dp)
        if (maxHeight < 375.dp && maxWidth >= 580.dp) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.width(278.dp).verticalScroll(rememberScrollState()), verticalArrangement = gap) { controls() }
                Column(Modifier.weight(1f), verticalArrangement = gap) { results() }
            }
        } else {
            val controlsHeight = maxHeight * 0.55f
            Column(verticalArrangement = gap) {
                Column(Modifier.heightIn(max = controlsHeight).verticalScroll(rememberScrollState()), verticalArrangement = gap) { controls() }
                results()
            }
        }
    }
}

private fun GatewayPlugin.glyph() = when (category) {
    "Colour" -> Icons.Rounded.Palette
    "Dates & time" -> Icons.Rounded.CalendarMonth
    "Developer" -> Icons.Rounded.Terminal
    "Game art" -> Icons.Rounded.SportsEsports
    "JSON" -> Icons.Rounded.DataObject
    "Local AI" -> Icons.Rounded.Memory
    "Markdown" -> Icons.Rounded.Description
    "Numbers" -> Icons.Rounded.Calculate
    "Rendering" -> Icons.Rounded.ViewInAr
    "Tables" -> Icons.Rounded.TableChart
    "Text encoding" -> Icons.Rounded.TextFields
    "Video & audio" -> Icons.Rounded.GraphicEq
    "Web & links" -> Icons.Rounded.Link
    "Writing" -> Icons.Rounded.Edit
    else -> if (publicConnection) Icons.Rounded.Public else Icons.Rounded.Computer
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
    val tint by animateColorAsState(
        when {
            enabled -> colors.primary
            item.publicConnection -> colors.tertiary
            else -> colors.secondary
        },
        label = "Plugin state"
    )
    OutlinedCard(onClick = open, modifier = Modifier.fillMaxWidth(), enabled = canOpen) {
        Column(
            Modifier.animateContentSize().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(shape = RoundedCornerShape(12.dp), color = tint.copy(alpha = 0.1f)) {
                    Icon(
                        item.glyph(),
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
private fun GatewayPublicSearch(
    fields: GatewaySearchFields,
    ready: Boolean,
    update: (GatewaySearchFields) -> Unit,
    advanced: () -> Unit,
    search: (String) -> Unit
) {
    if (fields.spec.mode == "query") {
        OutlinedTextField(
            value = fields.query,
            onValueChange = { if (it.length <= PLUGIN_INPUT_BYTES) update(fields.copy(query = it)) },
            modifier = Modifier.fillMaxWidth().testTag("gateway_public_query"),
            label = { Text("Search terms") },
            leadingIcon = { Icon(Icons.Rounded.Search, null) },
            isError = fields.query.isNotEmpty() && !fields.validQuery,
            supportingText = { Text("${fields.query.length} / ${fields.spec.limit} characters") },
            enabled = ready,
            singleLine = true
        )
    } else {
        Text("Enter public coordinates in decimal degrees. Your device location is never read.", style = MaterialTheme.typography.bodySmall)
        fun valid(value: String, bound: Int) = value.isEmpty() || fields.coordinate(value, bound) != null
        OutlinedTextField(
            value = fields.latitude,
            onValueChange = { if (it.length <= 32) update(fields.copy(latitude = it)) },
            modifier = Modifier.fillMaxWidth().testTag("gateway_public_latitude"),
            label = { Text("Latitude · −90 to 90") },
            isError = !valid(fields.latitude, 90),
            enabled = ready,
            singleLine = true
        )
        OutlinedTextField(
            value = fields.longitude,
            onValueChange = { if (it.length <= 32) update(fields.copy(longitude = it)) },
            modifier = Modifier.fillMaxWidth().testTag("gateway_public_longitude"),
            label = { Text("Longitude · −180 to 180") },
            isError = !valid(fields.longitude, 180),
            enabled = ready,
            singleLine = true
        )
    }
    val command = fields.command()
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button({ command?.let(search) }, enabled = ready && command != null) { Text("Search provider") }
        TextButton(advanced, enabled = ready) { Text("Advanced JSON") }
    }
}

@Composable
private fun GatewayResultActions(plugin: GatewayPlugin, visible: String, ready: Boolean, carry: (() -> Unit)?) {
    val context = LocalContext.current
    // Match ShareInbox's character limit, including attribution. Never trim a result silently.
    val draft = "Gateway result · ${plugin.title}\n$visible"
    val fits = draft.length <= INCOMING_SHARE_TEXT_LIMIT
    var unavailable by remember(visible) { mutableStateOf(false) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (fits) {
            Button({
                val review = Intent(context, ShareIncomingActivity::class.java).apply {
                    action = Intent.ACTION_SEND
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, draft)
                }
                try {
                    context.startActivity(review)
                    unavailable = false
                } catch (_: ActivityNotFoundException) {
                    unavailable = true
                } catch (_: SecurityException) {
                    unavailable = true
                }
            }, enabled = ready) { Text("Review in chat") }
        }
        if (carry != null) OutlinedButton(carry, enabled = ready) { Text("Use in another tool") }
    }
    if (!fits || unavailable) {
        Text(
            if (!fits) "This result is too long for a chat draft. Select a shorter passage to copy." else "Couldn’t open the draft. Select the result to copy it.",
            style = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
private fun PluginWorkbench(
    plugin: GatewayPlugin,
    instant: Boolean,
    ready: Boolean,
    input: String,
    result: GatewayWorkbenchResult?,
    fields: GatewaySearchFields?,
    advanced: Boolean,
    edit: (String) -> Unit,
    update: (GatewaySearchFields) -> Unit,
    advancedMode: (Boolean) -> Unit,
    toggleResult: () -> Unit,
    submit: (GatewayPluginRequest) -> Unit,
    carry: () -> Unit
) {
    val enabled = plugin.state == "enabled"
    val installed = plugin.state != "available"
    val publicConnection = plugin.publicConnection
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(plugin.description, style = MaterialTheme.typography.bodyMedium)
        if (publicConnection) {
            Text(
                if (fields != null && !advanced) {
                    "Search provider sends these fields to ${plugin.title} through your Gateway."
                } else {
                    "List operations stays on your PC. Other requests can send your input to the provider over the internet."
                },
                style = MaterialTheme.typography.bodySmall
            )
        }
        @Composable
        fun Management() {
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
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
        }
        if (!enabled) Management()
        if (enabled && fields != null && !advanced) {
            GatewayPublicSearch(fields, ready, update, {
                edit(input)
                advancedMode(true)
            }) { submit(GatewayPluginRequest("run", plugin.id, it)) }
        } else {
            val size = input.toByteArray().size
            val valid = size <= PLUGIN_INPUT_BYTES && '\u0000' !in input
            OutlinedTextField(
                input,
                { if (it.length <= PLUGIN_INPUT_BYTES * 2) edit(it) },
                modifier = Modifier.fillMaxWidth().testTag("gateway_plugin_input"),
                enabled = ready,
                label = { Text(if (publicConnection) "Input (JSON)" else "Input") },
                minLines = 2,
                maxLines = 8,
                isError = !valid,
                supportingText = { Text("$size / $PLUGIN_INPUT_BYTES bytes") }
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button({ submit(GatewayPluginRequest("run", plugin.id, input)) }, enabled = ready && enabled && input.isNotBlank() && valid) {
                    Text(
                        when {
                            !publicConnection -> "Run on PC"
                            input == GATEWAY_LIST_OPERATIONS -> "List operations"
                            else -> "Run via Gateway"
                        }
                    )
                }
                TextButton({ edit(plugin.example) }, enabled = ready) { Text("Use example") }
                if (fields != null) {
                    TextButton({
                        update(fields)
                        advancedMode(false)
                    }, enabled = ready) { Text("Simple search") }
                }
            }
        }
        if (result != null && enabled) {
            val sample = result.sample
            if (sample != null && (fields == null || advanced)) {
                val lookup = "arguments" in sample
                Text(
                    if (lookup) "Load a sample to edit it before running a public lookup." else "Load the operation name, then run it to request the provider’s fields.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedButton({ edit(sample.toString()) }, enabled = ready) {
                    Text(if (lookup) "Edit sample lookup" else "Inspect fields")
                }
            }
            val focus = LocalFocusManager.current
            val anchor = remember { BringIntoViewRequester() }
            LaunchedEffect(result.text) {
                focus.clearFocus()
                anchor.bringIntoView()
            }
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (result.failed) "Lookup failed" else "Result",
                    modifier = Modifier.bringIntoViewRequester(anchor),
                    style = MaterialTheme.typography.titleMedium,
                    color = if (result.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                )
                if (result.summary != null) {
                    TextButton(toggleResult) { Text(if (result.raw) "View summary" else "View JSON") }
                }
                val visible = result.visible
                if (!result.failed && result.text.isNotBlank() && '\u0000' !in result.text && visible.isNotBlank() && '\u0000' !in visible) {
                    GatewayResultActions(plugin, visible, ready, carry.takeIf { visible.toByteArray().size <= PLUGIN_INPUT_BYTES })
                }
                SelectionContainer { Text(visible.ifEmpty { "Empty result" }) }
            }
        }
        if (enabled) {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Manage on PC", style = MaterialTheme.typography.titleSmall)
                    Management()
                }
            }
        }
    }
}
