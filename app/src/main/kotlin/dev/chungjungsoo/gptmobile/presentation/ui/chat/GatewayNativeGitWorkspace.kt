package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import dev.chungjungsoo.gptmobile.data.github.GatewayAgentWorkspace
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringBinding
import dev.chungjungsoo.gptmobile.data.github.workspaceFlag
import dev.chungjungsoo.gptmobile.data.github.workspaceText
import dev.chungjungsoo.gptmobile.presentation.ui.workspace.GitHubCodeDiff
import java.util.UUID
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Local candidates retain the ordinary source review and publication path. */
@Composable
internal fun GatewayNativeGitWorkspace(
    board: GatewayAgentWorkspace,
    binding: GatewayEngineeringBinding,
    enabled: Boolean,
    model: GatewayEngineeringViewModel,
    latest: JsonObject?
) {
    if (!board.canRun("git_merge") && board.nativeGitOperations.isEmpty()) return
    Text("Local merge and rebase", style = MaterialTheme.typography.titleMedium)
    Text("Prepare a candidate from an exact branch revision. Review and tests follow in the existing workspace.", style = MaterialTheme.typography.bodySmall)
    var mode by remember(board.jobId, board.headSha) { mutableStateOf("git_merge") }
    var branch by remember(board.jobId, board.headSha) { mutableStateOf(binding.request.base) }
    var target by remember(board.jobId, board.headSha) { mutableStateOf("") }
    var upstream by remember(board.jobId, board.headSha) { mutableStateOf("") }
    val sha = remember { Regex("[a-f0-9]{40}") }
    if (board.canRun(mode)) {
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            listOf("git_merge" to "Merge", "git_rebase" to "Rebase").forEach { (action, label) ->
                FilterChip(selected = mode == action, enabled = enabled && board.canRun(action), onClick = { mode = action }, label = { Text(label) })
            }
        }
        OutlinedTextField(branch, { branch = it.take(240) }, label = { Text("Target branch") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(target, { target = it.trim().lowercase().take(40) }, label = { Text("Observed target commit") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        if (mode == "git_rebase") OutlinedTextField(upstream, { upstream = it.trim().lowercase().take(40) }, label = { Text("Observed common ancestor commit") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        TextButton(
            enabled = enabled && branch.isNotBlank() && sha.matches(target) && (mode != "git_rebase" || sha.matches(upstream)),
            onClick = {
                model.workspaceCommand(
                    binding,
                    mode,
                    buildJsonObject {
                        put("operation_id", "git-${UUID.randomUUID()}")
                        put("target_branch", branch.trim())
                        put("target_sha", target)
                        if (mode == "git_rebase") put("upstream_sha", upstream)
                    }
                )
            }
        ) { Text("Prepare ${if (mode == "git_merge") "merge" else "rebase"} candidate") }
    }
    board.nativeGitOperations.forEach { operation ->
        val id = operation.workspaceText("operation_id") ?: return@forEach
        val state = operation.workspaceText("state").orEmpty()
        val observation = operation["observation"] as? JsonObject ?: JsonObject(emptyMap())
        val snapshot = observation.workspaceText("snapshot_sha256")
        val current = operation.workspaceText("source_sha") == board.headSha
        GatewayWorkspaceItem("${operation.workspaceText("kind").orEmpty()} · ${state.replace('_', ' ').lowercase()}") {
            Text("${operation.workspaceText("target_branch").orEmpty()} · ${operation.workspaceText("target_sha").orEmpty().take(12)}", style = MaterialTheme.typography.bodySmall)
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                listOf("git_status" to "Check operation", "git_import" to "Import candidate", "git_continue" to "Continue", "git_abort" to "Abort").forEach { (action, label) ->
                    val applicable = when (action) {
                        "git_import" -> state == "COMPLETED"
                        "git_continue" -> state == "AWAITING_CONTINUE" && snapshot != null
                        "git_abort" -> state in setOf("CONFLICTED", "AWAITING_CONTINUE", "UNKNOWN", "PREPARED", "PREPARATION_INCOMPLETE") && snapshot != null
                        else -> true
                    }
                    if (board.canRun(action) && applicable) {
                        TextButton(
                            enabled = enabled && current,
                            onClick = {
                                model.workspaceCommand(
                                    binding,
                                    action,
                                    buildJsonObject {
                                        put("operation_id", id)
                                        if (action in setOf("git_continue", "git_abort")) put("snapshot_sha256", snapshot)
                                    }
                                )
                            }
                        ) { Text(label) }
                    }
                }
            }
            (observation["conflicts"] as? JsonArray)?.filterIsInstance<JsonObject>()?.forEach conflictEntry@{ conflict ->
                val path = conflict.workspaceText("path") ?: return@conflictEntry
                val observed = latest?.takeIf { it.workspaceText("operation_id") == id && it.workspaceText("path") == path && it["working_sha256"] == conflict["working_sha256"] }
                val observedText = observed?.workspaceText("content").orEmpty()
                var replacement by remember(id, path, conflict["working_sha256"], observed?.workspaceFlag("complete")) { mutableStateOf(if (observed?.workspaceFlag("complete") == true) observedText else "") }
                var deleted by remember(id, path, conflict["working_sha256"]) { mutableStateOf(false) }
                Text(path, style = MaterialTheme.typography.titleSmall)
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    if (board.canRun("git_conflict")) {
                        TextButton(enabled = enabled && current, onClick = {
                            model.workspaceCommand(
                                binding,
                                "git_conflict",
                                buildJsonObject {
                                    put("operation_id", id)
                                    put("path", path)
                                }
                            )
                        }) { Text("Read conflict") }
                    }
                    val next = (observed?.get("next_line") as? JsonPrimitive)?.intOrNull
                    if (next != null && board.canRun("git_conflict")) {
                        TextButton(enabled = enabled && current, onClick = {
                            model.workspaceCommand(
                                binding,
                                "git_conflict",
                                buildJsonObject {
                                    put("operation_id", id)
                                    put("path", path)
                                    put("start_line", next)
                                }
                            )
                        }) { Text("Read next lines") }
                    }
                }
                if (observed != null) SelectionContainer { GitHubCodeDiff(observedText) }
                if (board.canRun("git_resolve") && state == "CONFLICTED" && snapshot != null) {
                    OutlinedTextField(replacement, { if (it.toByteArray().size <= 48_000) replacement = it }, label = { Text("Complete resolved file (up to 48 KB)") }, enabled = enabled && !deleted, modifier = Modifier.fillMaxWidth())
                    Row {
                        Checkbox(checked = deleted, onCheckedChange = { deleted = it }, enabled = enabled)
                        Text("Delete this file")
                    }
                    val arguments = buildJsonObject {
                        put("operation_id", id)
                        put("snapshot_sha256", snapshot)
                        put(
                            "resolutions",
                            JsonArray(
                                listOf(
                                    buildJsonObject {
                                        put("path", path)
                                        put("working_sha256", conflict["working_sha256"] ?: JsonNull)
                                        put("content", if (deleted) JsonNull else JsonPrimitive(replacement))
                                    }
                                )
                            )
                        )
                    }
                    TextButton(enabled = enabled && current && arguments.toString().toByteArray().size <= 64_000, onClick = { model.workspaceCommand(binding, "git_resolve", arguments) }) { Text("Save resolution") }
                }
            }
            GatewayWorkspaceReceipt("Native Git evidence", operation.toString())
        }
    }
}
