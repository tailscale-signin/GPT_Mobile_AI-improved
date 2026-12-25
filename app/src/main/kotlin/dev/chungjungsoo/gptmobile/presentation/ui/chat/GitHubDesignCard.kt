package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.github.GitHubDesign
import dev.chungjungsoo.gptmobile.data.github.GitHubDesignChecklist
import dev.chungjungsoo.gptmobile.data.github.GitHubDesignFeature
import dev.chungjungsoo.gptmobile.data.github.GitHubDesignSelection
import dev.chungjungsoo.gptmobile.data.github.GitHubDesignVerification
import kotlinx.coroutines.launch

/** Each response owns its selection. Loading finishes before edits are enabled. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GitHubDesignCard(
    design: GitHubDesign,
    storageKey: String,
    run: dev.chungjungsoo.gptmobile.data.database.entity.AgentRun?,
    response: dev.chungjungsoo.gptmobile.data.database.entity.MessageV2?,
    loadProof: suspend (String, dev.chungjungsoo.gptmobile.data.database.entity.AgentRun, dev.chungjungsoo.gptmobile.data.database.entity.MessageV2) -> Set<String>,
    learningAllowed: Boolean,
    states: kotlinx.coroutines.flow.StateFlow<Map<String, GitHubDesignSelection>>,
    load: (String, GitHubDesign) -> Unit,
    save: (String, GitHubDesignSelection) -> Unit,
    implement: (String, GitHubDesignSelection) -> Unit,
    enabled: Boolean
) {
    val allStates by states.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var visibleCount by remember(storageKey) { mutableStateOf(40) }
    var query by remember(storageKey) { mutableStateOf("") }
    var expanded by remember(storageKey) { mutableStateOf(emptySet<String>()) }
    var custom by remember(storageKey) { mutableStateOf("") }
    var showCustom by remember(storageKey) { mutableStateOf(false) }
    var preview by remember(storageKey) { mutableStateOf(false) }
    var compare by remember(storageKey) { mutableStateOf(false) }
    val deliveredResponse = response?.takeIf { run?.completedAt != null }
    var proof by remember(storageKey, run?.runId, run?.ownershipFence, run?.status, deliveredResponse) { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(storageKey, run?.runId, run?.ownershipFence, run?.status, deliveredResponse) {
        proof = if (run != null && deliveredResponse != null) loadProof(storageKey, run, deliveredResponse) else emptySet()
    }
    LaunchedEffect(storageKey, design) { load(storageKey, design) }
    val current = allStates[storageKey] ?: return
    fun update(next: GitHubDesignSelection) {
        save(storageKey, next)
    }
    val features = current.design.features
    val fraction = current.selected.size.toFloat() / features.size.coerceAtLeast(1)
    Card(Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("github_design_checklist")) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Design configuration", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(current.design.title, style = MaterialTheme.typography.titleLarge)
            Text("${current.selected.size} of ${features.size} selected · ${(fraction * 100).toInt()}%", style = MaterialTheme.typography.bodyMedium)
            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { update(GitHubDesignChecklist.change(current, features.map { it.id })) }) { Text("Select all") }
                TextButton(onClick = { update(GitHubDesignChecklist.change(current, features.filter { it.recommended }.map { it.id })) }) { Text("Recommended") }
                TextButton(onClick = { update(GitHubDesignChecklist.change(current, emptyList())) }) { Text("Clear") }
                TextButton(onClick = { update(GitHubDesignChecklist.undo(current)) }, enabled = current.undo.isNotEmpty()) { Text("Undo") }
                TextButton(onClick = { update(GitHubDesignChecklist.redo(current)) }, enabled = current.redo.isNotEmpty()) { Text("Redo") }
                TextButton(onClick = { update(GitHubDesignChecklist.change(current, GitHubDesignChecklist.initial(current.design).selected)) }) { Text("Reset") }
            }
            if (features.size > 6) {
                OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth().testTag("github_design_search"), label = { Text("Search features") }, singleLine = true)
            }
            val filtered = features.filter { query.isBlank() || "${it.title} ${it.description} ${it.category} ${it.id}".contains(query, ignoreCase = true) }
            filtered.take(visibleCount).groupBy { it.category }.forEach { (category, group) ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(category, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    TextButton(onClick = { update(GitHubDesignChecklist.change(current, current.selected + filtered.filter { it.category == category }.map { it.id })) }) {
                        Text(if (query.isBlank()) "Select group" else "Select matches")
                    }
                }
                group.forEach { feature ->
                    val open = feature.id in expanded
                    Column(Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val checked = feature.id in current.selected
                            Row(
                                Modifier.weight(1f).testTag("github_design_feature_${feature.id}").toggleable(
                                    value = checked,
                                    enabled = !feature.mandatory,
                                    role = Role.Checkbox,
                                    onValueChange = { update(GitHubDesignChecklist.toggle(current, feature.id)) }
                                ).padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(checked = checked, onCheckedChange = null, enabled = !feature.mandatory)
                                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                    Text(feature.title, style = MaterialTheme.typography.bodyLarge)
                                    if (feature.recommended || feature.mandatory) {
                                        Text(if (feature.mandatory) "Required" else "Recommended", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                            }
                            TextButton(onClick = { expanded = if (open) expanded - feature.id else expanded + feature.id }) {
                                Text(if (open) "Less" else "Details")
                            }
                        }
                        if (open) {
                            Text(feature.description, style = MaterialTheme.typography.bodySmall)
                            Text("${feature.priority} priority · ${feature.complexity} complexity", style = MaterialTheme.typography.labelMedium)
                            if (feature.dependencies.isNotEmpty()) Text("Requires: ${feature.dependencies.joinToString()}", style = MaterialTheme.typography.bodySmall)
                            if (feature.conflicts.isNotEmpty()) Text("Conflicts: ${feature.conflicts.joinToString()}", style = MaterialTheme.typography.bodySmall)
                            feature.alternativeGroup?.let { Text("Alternative group: $it", style = MaterialTheme.typography.bodySmall) }
                            feature.acceptance.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                }
            }
            if (filtered.size > visibleCount) {
                TextButton(onClick = { visibleCount += 40 }) { Text("Show more features") }
            }
            TextButton(onClick = { showCustom = !showCustom }) { Text("Add requirement") }
            if (showCustom) {
                OutlinedTextField(custom, { custom = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Custom requirement") })
                TextButton(enabled = custom.isNotBlank(), onClick = {
                    val feature = GitHubDesignFeature(id = java.util.UUID.randomUUID().toString(), title = custom.trim(), category = "Custom")
                    val next = current.copy(design = current.design.copy(features = features + feature))
                    update(GitHubDesignChecklist.change(next, next.selected + feature.id))
                    custom = ""
                    showCustom = false
                }) { Text("Add") }
            }
            TextButton(onClick = { preview = !preview }) { Text(if (preview) "Hide configuration preview" else "Preview configuration") }
            if (preview) {
                features.filter { it.id in current.selected }.forEach { Text("• ${it.title}", style = MaterialTheme.typography.bodySmall) }
            }
            if (current.previous.isNotEmpty()) {
                TextButton(onClick = { compare = !compare }) { Text(if (compare) "Hide revision comparison" else "Compare with previous revision") }
                if (compare) {
                    val previous = current.previous.last()
                    val old = previous.features.associateBy { it.id }
                    val latest = features.associateBy { it.id }
                    Text("Revision ${previous.revision} → ${current.design.revision}", style = MaterialTheme.typography.titleSmall)
                    features.filter { it.id !in old }.forEach { Text("Added · ${it.title}", style = MaterialTheme.typography.bodySmall) }
                    previous.features.filter { it.id !in latest }.forEach { Text("Removed · ${it.title}", style = MaterialTheme.typography.bodySmall) }
                    features.filter { it.id in old && old[it.id] != it }.forEach { Text("Changed · ${it.title}", style = MaterialTheme.typography.bodySmall) }
                }
            }
            if (current.submitted.isNotEmpty()) {
                Text("Implementation requested · ${current.submitted.size} features", style = MaterialTheme.typography.titleSmall)
                Text(
                    if (run == null) "Waiting for a workflow record." else "Workflow status: ${run.status}",
                    style = MaterialTheme.typography.bodySmall
                )
                val verified = GitHubDesignVerification.verifiedFeatures(current.design, proof).intersect(current.submitted)
                Text("${verified.size} of ${current.submitted.size} features verified", style = MaterialTheme.typography.bodySmall)
                features.filter { it.id in current.submitted }.take(visibleCount).forEach {
                    Text("• ${it.title} · ${if (it.id in verified) "verified" else "verification pending"}", style = MaterialTheme.typography.bodySmall)
                }
            }
            if (learningAllowed) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = current.learnPreferences,
                        onCheckedChange = { update(current.copy(learnPreferences = it)) }
                    )
                    Text("Remember choices for this workspace", style = MaterialTheme.typography.bodySmall)
                }
            }
            TextButton(onClick = {
                scope.launch {
                    val text = features.filter { it.id in current.selected }.joinToString("\n") { "- ${it.title}: ${it.description}" }
                    dev.chungjungsoo.gptmobile.util.SafeClipboard.copy(context, "${current.design.title}\n$text")
                }
            }) { Text("Copy selected design (${current.selected.size})") }
            Button(onClick = { implement(storageKey, current) }, enabled = enabled && current.selected.isNotEmpty(), modifier = Modifier.testTag("github_design_implement")) {
                Text("Implement selected (${current.selected.size})")
            }
            TextButton(enabled = enabled, onClick = {
                val all = GitHubDesignChecklist.change(current, features.map { it.id })
                update(all)
                implement(storageKey, all)
            }) { Text("Implement all compatible") }
        }
    }
}
