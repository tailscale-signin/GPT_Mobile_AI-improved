package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chungjungsoo.gptmobile.data.agent.tool.AgentToolResolver
import dev.chungjungsoo.gptmobile.data.agent.tool.ProfileInventoryKey
import dev.chungjungsoo.gptmobile.data.agent.tool.ProfileInventoryStatus
import dev.chungjungsoo.gptmobile.data.github.GitHubChatProfileOverride
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.presentation.common.FadingModalBottomSheet
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@HiltViewModel
internal class ProfileToolInventoryViewModel @Inject constructor(private val resolver: AgentToolResolver) : ViewModel() {
    suspend fun inventory(uid: String, refresh: Boolean) = resolver.profileInventory(uid, refresh)
    suspend fun repair(source: ProfileInventoryKey) = resolver.repairProfileInventory(source)

    suspend fun verify(uid: String, workspace: GitHubConversationContext?): Pair<List<ProfileInventoryStatus>, Set<Pair<String, String>>> {
        val sources = inventory(uid, true)
        val mounted = resolver.resolve(uid, workspace?.let { dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig(github = it) }, cachedCataloguesOnly = true)
            .filter { it.tool.definition.modelVisible }.associateBy { it.modelToolName }
        val authorized = buildSet {
            sources.filterNot { it.blocked || it.refreshFailed }.forEach { status ->
                val source = status.source
                for (entry in status.snapshot?.tools.orEmpty()) {
                    val admitted = mounted[entry.alias]
                    val available = when {
                        entry.unavailableReason != null -> false
                        source.gateway != null -> entry.assigned
                        source.connection != null -> admitted != null && admitted.connectionUid == source.connection.connectionUid && admitted.realToolName == entry.name
                        else -> admitted != null && admitted.tool.definition.contractSchema == entry.input
                    }
                    if (available) add(source.key.source to entry.alias)
                }
            }
        }
        return sources to authorized
    }
}

@Composable
internal fun ProfileToolIntelligencePanel(uid: String, prefs: GitHubChatProfileOverride, workspace: GitHubConversationContext?, onSettings: (GitHubChatProfileOverride) -> Unit, onManageConnections: (() -> Unit)? = null) {
    GitHubSettingsSection("Tool Intelligence", if (prefs.persistentToolInventory) "Profile inventory enabled" else "Profile inventory off") {
        GitHubOverrideSwitch("Persistent inventory", "Save tool contracts in the encrypted local database.", prefs.persistentToolInventory, true) { onSettings(prefs.copy(persistentToolInventory = it)) }
        GitHubOverrideSwitch("Automatic schema updates", "Reconcile installed sources during active use.", prefs.automaticToolUpdates, prefs.persistentToolInventory) { onSettings(prefs.copy(automaticToolUpdates = it)) }
        GitHubOverrideSwitch("Intelligent tool selection", "Select relevant contracts before the model requests more tools.", prefs.proactiveToolSelection, prefs.persistentToolInventory) { onSettings(prefs.copy(proactiveToolSelection = it)) }
        GitHubOverrideSwitch("Automatic recovery", "Refresh the affected connection after a missing tool or a rejected schema.", prefs.automaticToolRecovery, prefs.persistentToolInventory) { onSettings(prefs.copy(automaticToolRecovery = it)) }
        GitHubOverrideSwitch("Adaptive context optimization", "Resize the selected schemas when routing to a smaller model.", prefs.adaptiveToolContext, prefs.persistentToolInventory) { onSettings(prefs.copy(adaptiveToolContext = it)) }
        GitHubOverrideSwitch("Reliability ranking", "Prefer the more reliable tool when two tools match equally well.", prefs.toolReliabilityRanking, prefs.persistentToolInventory) { onSettings(prefs.copy(toolReliabilityRanking = it)) }
        GitHubOverrideSwitch("Automatic argument correction", "Correct unambiguous integer and boolean spellings before validation.", prefs.correctToolArgumentTypes, prefs.persistentToolInventory) { onSettings(prefs.copy(correctToolArgumentTypes = it)) }
        Text("Automatic argument validation and live permission checks are always active.")
        if (prefs.persistentToolInventory) key(uid) { ProfileToolInventoryControls(uid, workspace, onManageConnections) }
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun ProfileToolInventoryControls(uid: String, workspace: GitHubConversationContext?, onManageConnections: (() -> Unit)?, model: ProfileToolInventoryViewModel = hiltViewModel()) {
    var sources by remember { mutableStateOf(emptyList<ProfileInventoryStatus>()) }
    var busy by remember { mutableStateOf(true) }
    var details by remember { mutableStateOf(false) }
    var healthOpen by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var generation by remember { mutableStateOf(0L) }
    var authorized by remember { mutableStateOf<Set<Pair<String, String>>?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    suspend fun load(refresh: Boolean, verify: Boolean) {
        val token = ++generation
        busy = true
        try {
            authorized = null
            val result = if (verify) {
                model.verify(uid, workspace)
            } else {
                model.inventory(uid, refresh) to null
            }
            if (token == generation) {
                sources = result.first
                authorized = result.second
                message = if (sources.any { it.refreshFailed }) "Some sources could not refresh. Their last complete inventories are shown where available." else ""
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (token == generation) message = "Inventory unavailable. Check the profile and connection."
        } finally {
            if (token == generation) busy = false
        }
    }
    suspend fun repair(source: ProfileInventoryKey) {
        if (source.profile != uid || sources.none { it.source.key == source }) return
        val token = ++generation
        busy = true
        authorized = null
        try {
            val refreshed = model.repair(source)
            if (token == generation) {
                if (refreshed != null) {
                    sources = sources.map { if (it.source.key == source) refreshed else it }
                    message = "Refreshed ${refreshed.source.label}. Its current tool list and saved execution history are shown below."
                } else {
                    message = "This source changed or its refreshed inventory could not be saved. Check current availability before repairing it again."
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (token == generation) message = "This source could not refresh. Its last complete inventory remains saved; review its connection settings."
        } finally {
            if (token == generation) busy = false
        }
    }
    LaunchedEffect(uid, workspace) {
        dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation.changes.collect {
            authorized = null
            sources = emptyList()
            load(false, false)
        }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    val report = inventoryReport(sources, authorized)
                    withContext(Dispatchers.IO) { requireNotNull(context.contentResolver.openOutputStream(uri)).bufferedWriter().use { it.write(report) } }
                    message = "Inventory diagnostics exported."
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    message = "Could not write inventory diagnostics."
                }
            }
        }
    }
    val count = sources.sumOf { it.snapshot?.tools?.size ?: 0 }
    val verified = sources.sumOf { s -> s.snapshot?.tools.orEmpty().count { (s.health[it.fingerprint]?.successes ?: 0) > 0 } }
    Text(if (busy) "Checking inventory…" else "$count discovered · $verified with a successful recorded execution")
    Text("${sources.count { it.snapshot != null }} of ${sources.size} sources cached · ${sources.count { it.blocked }} currently blocked")
    authorized?.let { mounted ->
        val available = sources.sumOf { s -> s.snapshot?.tools.orEmpty().count { (s.source.key.source to it.alias) in mounted } }
        Text("$available available at verification · ${count - available} outside current admission")
    }
    if (message.isNotEmpty()) Text(message)
    OutlinedButton({ scope.launch { load(true, false) } }, enabled = !busy) { Text("Refresh tool inventory") }
    OutlinedButton({ scope.launch { load(true, true) } }, enabled = !busy) { Text("Check current availability") }
    OutlinedButton({ healthOpen = true }, enabled = !busy) { Text("Tool health and repair") }
    Text("Availability checks do not execute tools. Execution history belongs to its recorded settings and schema.")
    TextButton({ details = true }, enabled = count > 0) { Text("View complete tool inventory") }
    TextButton({ export.launch("profile-tool-inventory.json") }, enabled = !busy && sources.isNotEmpty()) { Text("Export inventory diagnostics") }
    if (healthOpen) {
        ProfileToolHealthSheet(
            sources,
            authorized,
            busy,
            message,
            onRepair = { source -> scope.launch { repair(source) } },
            onCheckAvailability = { scope.launch { load(true, true) } },
            onManageConnections = onManageConnections?.let { open ->
                {
                    healthOpen = false
                    open()
                }
            },
            onDismiss = { healthOpen = false }
        )
    }
    if (details) {
        var query by remember { mutableStateOf("") }
        var expanded by remember { mutableStateOf<Pair<String, String>?>(null) }
        FadingModalBottomSheet(onDismissRequest = { details = false }) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(query, { query = it }, label = { Text("Search names, capabilities and descriptions") }, modifier = Modifier.fillMaxWidth())
                LazyColumn(Modifier.heightIn(max = 480.dp)) {
                    for (source in sources) {
                        val snapshot = source.snapshot ?: continue
                        item { Text("${source.source.label} · ${if (snapshot.recovered) "Recovered previous snapshot" else "Integrity verified"} · ${DateFormat.getDateTimeInstance().format(Date(snapshot.observedAt))}") }
                        items(snapshot.tools.filter { listOf(it.name, it.alias, it.family, it.description).any { text -> text.contains(query, true) } }, key = { "${source.source.key.source}:${it.name}" }) { tool ->
                            val id = source.source.key.source to tool.name
                            Column(Modifier.fillMaxWidth().clickable { expanded = if (expanded == id) null else id }) {
                                Text(tool.alias)
                                Text("${tool.family} · ${if (tool.assigned) "Assigned" else "Unassigned"}")
                                tool.unavailableReason?.let { Text("Unavailable · $it") }
                                if (expanded == id) {
                                    Text(tool.description)
                                    Text("Permission policy · ${tool.permission}")
                                    Text("Input schema\n${tool.input}")
                                    tool.output?.let { Text("Output schema\n$it") }
                                    if (tool.dependencies.isNotEmpty()) Text("Dependencies · ${tool.dependencies.joinToString()}")
                                    Text(source.qualification(tool, System.currentTimeMillis()).summary)
                                    source.failureLessons.filter { it.fingerprint == tool.fingerprint }.take(3).forEach { lesson ->
                                        Text("${lesson.action?.let { "$it · " }.orEmpty()}${lesson.remedy.guidance} (${lesson.failures} observed)")
                                    }
                                    source.health[tool.fingerprint]?.let { history ->
                                        Text("${history.successes} successful · ${history.failures} failed")
                                        history.lastSuccessAt?.let { Text("Last success: ${DateFormat.getDateTimeInstance().format(Date(it))}") }
                                        history.lastFailureAt?.let { Text("Last failure: ${DateFormat.getDateTimeInstance().format(Date(it))} · ${history.lastError}") }
                                        if (history.consecutiveFailures > 0) Text("${history.consecutiveFailures} consecutive failures")
                                    }
                                    Text("Schema fingerprint · ${tool.fingerprint}")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun inventoryReport(sources: List<ProfileInventoryStatus>, authorized: Set<Pair<String, String>>?) = buildJsonObject {
    put("schema", "github.profile-tool-inventory.v1")
    put(
        "sources",
        JsonArray(
            sources.map { source ->
                buildJsonObject {
                    put("source", source.source.key.source)
                    put("complete_snapshot", source.snapshot != null)
                    put("recovered", source.snapshot?.recovered == true)
                    put("refresh_failed", source.refreshFailed)
                    put("refresh_due", source.snapshot?.fresh(System.currentTimeMillis()) == false)
                    put("connection_blocked", source.blocked)
                    source.snapshot?.observedAt?.let { put("observed_at", it) }
                    put(
                        "tools",
                        JsonArray(
                            source.snapshot?.tools.orEmpty().map { tool ->
                                buildJsonObject {
                                    put("tool", tool.alias)
                                    put("fingerprint", tool.fingerprint)
                                    put("assigned", tool.assigned)
                                    put("schema_available", tool.unavailableReason == null)
                                    tool.unavailableReason?.let { put("unavailable_reason", it) }
                                    authorized?.let { put("admitted_at_verification", (source.source.key.source to tool.alias) in it) }
                                    val health = source.health[tool.fingerprint]
                                    put("operational_qualification", source.qualification(tool, System.currentTimeMillis()).receipt())
                                    put("recent_failure_guidance", JsonArray(source.failureLessons.filter { it.fingerprint == tool.fingerprint }.take(3).map { it.receipt(System.currentTimeMillis()) }))
                                    put("successful_executions", health?.successes ?: 0)
                                    put("failed_executions", health?.failures ?: 0)
                                    health?.lastError?.let { put("last_error", it) }
                                    health?.lastSuccessAt?.let { put("last_success_at", it) }
                                    health?.lastFailureAt?.let { put("last_failure_at", it) }
                                    health?.consecutiveFailures?.let { put("consecutive_failures", it) }
                                }
                            }
                        )
                    )
                }
            }
        )
    )
}.toString()
