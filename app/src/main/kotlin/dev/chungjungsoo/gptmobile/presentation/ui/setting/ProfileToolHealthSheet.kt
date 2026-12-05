package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.tool.ProfileInventoryKey
import dev.chungjungsoo.gptmobile.data.agent.tool.ProfileInventoryStatus
import dev.chungjungsoo.gptmobile.presentation.common.FadingModalBottomSheet
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun ProfileToolHealthSheet(
    sources: List<ProfileInventoryStatus>,
    admitted: Set<Pair<String, String>>?,
    busy: Boolean,
    message: String,
    onRepair: (ProfileInventoryKey) -> Unit,
    onCheckAvailability: () -> Unit,
    onManageConnections: (() -> Unit)?,
    onDismiss: () -> Unit
) {
    val retryTimes = sources.mapNotNull { it.discovery?.retryAtMillis?.takeIf { time -> time in 1 until Long.MAX_VALUE } }.distinct().sorted()
    val now by produceState(System.currentTimeMillis(), retryTimes) {
        value = System.currentTimeMillis()
        while (true) {
            val next = retryTimes.firstOrNull { it > value } ?: break
            delay((next - value).coerceIn(1L, 60_000L))
            value = System.currentTimeMillis()
        }
    }
    FadingModalBottomSheet(onDismissRequest = onDismiss) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 620.dp).testTag("profile-tool-health"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Text("Tool health and repair", style = MaterialTheme.typography.titleLarge)
                Text("Review this profile's connections, current tool availability and observed execution history.", style = MaterialTheme.typography.bodyMedium)
                if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = onCheckAvailability, enabled = !busy) { Text(if (busy) "Checking…" else "Check current availability") }
                onManageConnections?.let { open -> TextButton(onClick = open, enabled = !busy) { Text("Open connection settings") } }
                Text("Availability checks read tool definitions and current settings. They do not run the tools.", style = MaterialTheme.typography.bodySmall)
            }
            if (sources.isEmpty()) item { Text("No inventory is available for this profile. Check its tool switches and assigned connections.") }
            for (source in sources) {
                val summary = ProfileToolHealthPresentation.source(source, now)
                item(key = "${source.source.key.source}:${source.source.key.authority}") {
                    OutlinedCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(source.source.label, style = MaterialTheme.typography.titleMedium)
                            Text(summary.title, style = MaterialTheme.typography.titleSmall)
                            Text(summary.detail, style = MaterialTheme.typography.bodySmall)
                            val tools = source.snapshot?.tools.orEmpty()
                            val successful = tools.count { (source.health[it.fingerprint]?.successes ?: 0) > 0 }
                            Text("${tools.size} discovered · $successful with a successful recorded execution", style = MaterialTheme.typography.bodySmall)
                            admitted?.let { current ->
                                val available = tools.count { (source.source.key.source to it.alias) in current }
                                Text("$available available in the last settings check", style = MaterialTheme.typography.bodySmall)
                            }
                            source.discovery?.retryAtMillis?.takeIf { it > now && it != Long.MAX_VALUE }?.let { Text("Retry after ${healthTime(it)}", style = MaterialTheme.typography.bodySmall) }
                            OutlinedButton(onClick = { onRepair(source.source.key) }, enabled = !busy && summary.refreshAvailable, modifier = Modifier.testTag("repair-tool-source:${source.source.key.source}")) { Text("Refresh this source") }
                            source.changes?.let { changes ->
                                Text("Changes since the previous inventory", style = MaterialTheme.typography.titleSmall)
                                Text("${changes.added.size} added · ${changes.removed.size} removed · ${changes.contractsChanged.size} contracts changed · ${changes.descriptionsChanged.size} other updates", style = MaterialTheme.typography.bodySmall)
                                val rows = changes.added.map { "Added: $it" } + changes.removed.map { "Removed: $it" } + changes.contractsChanged.map { "Contract changed: $it" } + changes.descriptionsChanged.map { "Details changed: $it" }
                                rows.take(8).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                                if (rows.size > 8) Text("${rows.size - 8} more changes", style = MaterialTheme.typography.bodySmall)
                            } ?: Text("No earlier complete inventory is available for comparison.", style = MaterialTheme.typography.bodySmall)
                            val recent = source.recentHistory.take(8)
                            val currentContracts = tools.map { it.fingerprint }.toSet()
                            Text("Recent execution", style = MaterialTheme.typography.titleSmall)
                            if (recent.isEmpty()) Text("No recorded execution for this source and current settings.", style = MaterialTheme.typography.bodySmall)
                            recent.forEach { event ->
                                val previous = if (event.fingerprint in currentContracts) "" else " · Previous definition"
                                Text("${event.name} · ${if (event.error == null) "Succeeded" else "Failed: ${event.error}"}$previous\n${healthTime(event.at)}", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
            item { Text("Execution history is bounded and belongs to this profile, model and connection settings. New or changed tools remain untested until an authorized call records its result.", style = MaterialTheme.typography.bodySmall) }
        }
    }
}

private fun healthTime(value: Long): String = DateFormat.getDateTimeInstance().format(Date(value))
