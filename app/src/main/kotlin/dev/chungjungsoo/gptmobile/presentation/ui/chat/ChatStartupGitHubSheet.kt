package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionType
import dev.chungjungsoo.gptmobile.data.github.GitHubComposerReadiness
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon
import dev.chungjungsoo.gptmobile.presentation.ui.setting.GitHubConnectionEntry
import dev.chungjungsoo.gptmobile.presentation.ui.setting.GitHubWorkspacePicker
import dev.chungjungsoo.gptmobile.presentation.ui.setting.GitHubWorkspaceState
import dev.chungjungsoo.gptmobile.presentation.ui.setting.GitHubWorkspaceViewModel
import dev.chungjungsoo.gptmobile.presentation.ui.setting.ToolConnectionsViewModel
import dev.chungjungsoo.gptmobile.presentation.ui.setting.gitHubConnectionHost
import dev.chungjungsoo.gptmobile.presentation.ui.setting.gitHubModeConnection
import dev.chungjungsoo.gptmobile.presentation.ui.setting.gitHubModeConnections
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A selection sheet only: the mounted chat retains its composer, attachments and room. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatStartupGitHubSheet(
    profileUid: String,
    selectedContext: GitHubConversationContext?,
    onSelected: (GitHubConversationContext) -> Unit,
    onDismiss: () -> Unit,
    onManageConnections: () -> Unit,
    toolConnections: ToolConnectionsViewModel = hiltViewModel()
) {
    val tools by toolConnections.uiState.collectAsStateWithLifecycle()
    val defaults: GitHubWorkspaceViewModel = hiltViewModel(key = "startup_github_defaults")
    var selectedConnectionUid by rememberSaveable(selectedContext?.connectionUid) { mutableStateOf(selectedContext?.connectionUid) }
    var defaultsLoaded by rememberSaveable(selectedContext?.connectionUid) { mutableStateOf(false) }
    var choosingAccount by rememberSaveable { mutableStateOf(false) }
    val candidates = gitHubModeConnections(tools)
    LaunchedEffect(toolConnections) { toolConnections.refresh() }
    LaunchedEffect(defaults, selectedContext?.connectionUid) {
        if (!defaultsLoaded) {
            if (selectedContext == null) selectedConnectionUid = defaults.lastConnectionUid()
            defaultsLoaded = true
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = Modifier.testTag("startup_github_sheet")
    ) {
        Box(Modifier.fillMaxWidth().fillMaxHeight(0.88f)) {
            if (!defaultsLoaded) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else if (choosingAccount) {
                StartupGitHubAccounts(
                    state = tools,
                    connections = candidates,
                    onSelect = {
                        selectedConnectionUid = it
                        choosingAccount = false
                    },
                    onDismiss = onDismiss,
                    onManageConnections = onManageConnections
                )
            } else if (selectedConnectionUid != null && gitHubModeConnection(tools, selectedConnectionUid) == null) {
                Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    StartupGitHubHeading(onDismiss)
                    Text("The selected GitHub connection is unavailable. Restore it or explicitly choose another account. Your message and attachments are kept.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(onClick = onManageConnections) { Text("Manage connections") }
                    if (candidates.isNotEmpty()) TextButton(onClick = { choosingAccount = true }) { Text("Choose another account") }
                }
            } else {
                // A retained account is never replaced by the first available account.
                // Restrict the existing connection entry to that explicit selection.
                val scoped = remember(tools, selectedConnectionUid) {
                    if (selectedConnectionUid == null) tools else tools.copy(connections = tools.connections.filter { it.connectionUid == selectedConnectionUid })
                }
                key(selectedConnectionUid) {
                    GitHubConnectionEntry(
                        state = scoped,
                        onBack = onDismiss,
                        onManageConnections = onManageConnections,
                        setup = {
                            Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                StartupGitHubHeading(onDismiss)
                                Text(
                                    if (selectedConnectionUid == null) {
                                        "Connect a GitHub account to choose its repository and branch. Your message and attachments stay in this chat."
                                    } else {
                                        "The selected GitHub connection is unavailable. Restore it or explicitly choose another account. Your message and attachments are kept."
                                    },
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Button(onClick = onManageConnections) { Text("Manage connections") }
                                if (candidates.isNotEmpty()) TextButton(onClick = { choosingAccount = true }) { Text("Choose another account") }
                            }
                        }
                    ) { connection ->
                        val workspace: GitHubWorkspaceViewModel = hiltViewModel(key = "chat_startup_github:${connection.connectionUid}")
                        StartupGitHubRepository(
                            connection = connection,
                            profileUid = profileUid,
                            initialContext = selectedContext?.takeIf { it.connectionUid == connection.connectionUid },
                            viewModel = workspace,
                            onSelected = { context ->
                                // Recheck the live connection inventory at the actual click.
                                if (gitHubModeConnection(toolConnections.uiState.value, connection.connectionUid) != null) {
                                    workspace.confirmStartupWorkspace(context) { onSelected(context) }
                                }
                            },
                            onDismiss = onDismiss,
                            onChooseAccount = { choosingAccount = true },
                            onManageConnections = onManageConnections
                        )
                    }
                }
            }
        }
    }
}

/** Cached names and SHAs remain display-only until the workspace refresh succeeds. */
internal fun startupGitHubContext(state: GitHubWorkspaceState, connectionUid: String, profileUid: String): GitHubConversationContext? {
    if (state.connection?.connectionUid != connectionUid ||
        state.connection.type != ToolConnectionType.GITHUB ||
        profileUid.isBlank() ||
        !state.uiReady ||
        state.busy ||
        state.authRefresh ||
        state.repositoryRefresh ||
        state.error != null ||
        state.composerReadiness != GitHubComposerReadiness.READY
    ) {
        return null
    }
    val selection = state.selection ?: return null
    return runCatching {
        GitHubConversationContext(
            connectionUid = connectionUid,
            owner = selection.owner,
            repo = selection.repo,
            ref = selection.ref,
            commitSha = state.headSha,
            mainProfileUid = profileUid,
            observedAtMillis = state.observedAt
        )
    }.getOrNull()
}

@Composable
private fun StartupGitHubHeading(onDismiss: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("GitHub workspace", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        IconButton(onClick = onDismiss) { ThemeIcon(Icons.Rounded.Close, "Close GitHub selection") }
    }
}

@Composable
private fun StartupGitHubAccounts(
    state: ToolConnectionsViewModel.ToolConnectionsUiState,
    connections: List<ToolConnection>,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
    onManageConnections: () -> Unit
) {
    LazyColumn(Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { StartupGitHubHeading(onDismiss) }
        item { Text("Choose the account and host for this chat.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(connections, key = { it.connectionUid }) { connection ->
            OutlinedButton(onClick = { onSelect(connection.connectionUid) }, modifier = Modifier.fillMaxWidth().testTag("startup_github_account_${connection.connectionUid}")) {
                Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(connection.name, style = MaterialTheme.typography.titleSmall)
                    Text(
                        listOfNotNull(state.gitHubAccounts[connection.connectionUid]?.login?.takeIf(String::isNotBlank)?.let { "@$it" }, gitHubConnectionHost(connection)).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
        if (connections.isEmpty()) item { Text("No connected GitHub accounts are available.") }
        item { TextButton(onClick = onManageConnections) { Text("Manage connections") } }
    }
}

@Composable
private fun StartupGitHubRepository(
    connection: ToolConnection,
    profileUid: String,
    initialContext: GitHubConversationContext?,
    viewModel: GitHubWorkspaceViewModel,
    onSelected: (GitHubConversationContext) -> Unit,
    onDismiss: () -> Unit,
    onChooseAccount: () -> Unit,
    onManageConnections: () -> Unit
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var repositoryMenu by rememberSaveable(connection.connectionUid) { mutableStateOf(false) }
    var branchMenu by rememberSaveable(connection.connectionUid) { mutableStateOf(false) }
    var installationMenu by rememberSaveable(connection.connectionUid) { mutableStateOf(false) }
    LaunchedEffect(viewModel, connection.connectionUid, initialContext) { viewModel.open(connection, initialContext) }
    val loading = state.busy || state.authRefresh || state.repositoryRefresh
    val current = state.connection?.connectionUid == connection.connectionUid
    val selected = startupGitHubContext(state, connection.connectionUid, profileUid)
    val installations = remember(state.installations) {
        state.installations.filter { it["suspended_at"] == null || it["suspended_at"] == JsonNull }
            .associate { row ->
                val id = row.startupText("id")
                val account = (row["account"] as? JsonObject)?.startupText("login").orEmpty()
                "${account.ifBlank { "GitHub App installation" }} · $id" to id
            }.filterValues(String::isNotBlank)
    }
    LazyColumn(Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { StartupGitHubHeading(onDismiss) }
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(connection.name, style = MaterialTheme.typography.titleMedium)
                    Text(listOfNotNull(state.login.takeIf(String::isNotBlank)?.let { "@$it" }, gitHubConnectionHost(connection)).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = onChooseAccount, enabled = !loading) { Text("Change") }
            }
        }
        if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        state.recoveryRepository?.let { repository ->
            item { Text("Saved edits for $repository are preserved. Select that repository or manage its edits in the GitHub workspace.", style = MaterialTheme.typography.bodySmall) }
        }
        if (state.appAuthorization) {
            item {
                OutlinedButton(onClick = { installationMenu = true }, enabled = current && !loading, modifier = Modifier.fillMaxWidth()) {
                    Text(installations.entries.firstOrNull { it.value == state.installationId }?.key ?: "Choose GitHub App installation")
                }
            }
        }
        item {
            OutlinedButton(onClick = { repositoryMenu = true }, enabled = current && !loading && (!state.appAuthorization || state.installationId != null), modifier = Modifier.fillMaxWidth().testTag("startup_github_repository")) {
                ThemeIcon(Icons.Rounded.FolderOpen, null, Modifier.padding(end = 8.dp))
                Text(state.selection?.fullName ?: "Choose repository")
            }
        }
        if (state.selection != null) {
            item {
                OutlinedButton(onClick = { branchMenu = true }, enabled = current && !loading, modifier = Modifier.fillMaxWidth().testTag("startup_github_branch")) {
                    ThemeIcon(Icons.Rounded.AccountTree, null, Modifier.padding(end = 8.dp))
                    Text(state.selection?.ref.orEmpty())
                }
            }
        }
        state.error?.let { error ->
            item {
                Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { viewModel.open(connection, initialContext) }, enabled = !loading) { Text("Retry connection") }
            }
        }
        item {
            Button(
                onClick = { startupGitHubContext(viewModel.state.value, connection.connectionUid, profileUid)?.let(onSelected) },
                enabled = selected != null,
                modifier = Modifier.fillMaxWidth().testTag("startup_github_confirm")
            ) { Text("Use this workspace") }
        }
        item { TextButton(onClick = onManageConnections) { Text("Manage connections") } }
    }
    if (installationMenu) {
        GitHubWorkspacePicker(
            title = "GitHub App installation", searchLabel = "Find installation", choices = installations.keys.toList(),
            selected = installations.entries.firstOrNull { it.value == state.installationId }?.key,
            loading = loading, error = state.error, more = state.moreInstallations,
            onLoadMore = viewModel::moreInstallations, onRetry = viewModel::onRepositoryPickerOpened,
            onDismiss = { installationMenu = false },
            onSelect = { label ->
                installations[label]?.let(viewModel::selectInstallation)
                installationMenu = false
            }
        )
    }
    if (repositoryMenu) {
        LaunchedEffect(viewModel, loading, state.error) {
            if (!loading && state.error == null) viewModel.onRepositoryPickerOpened()
        }
        GitHubWorkspacePicker(
            title = "Choose repository", searchLabel = "Find repository",
            choices = state.repositories.map { it.startupText("full_name") }.filter { it.substringBefore('/').isNotBlank() && it.substringAfter('/', "").isNotBlank() },
            selected = state.selection?.fullName, loading = loading, error = state.error, more = state.moreRepositories,
            onLoadMore = viewModel::moreRepositories, onRetry = viewModel::onRepositoryPickerOpened,
            onDismiss = { repositoryMenu = false },
            onSelect = { name ->
                repositoryMenu = false
                if (name != state.selection?.fullName || state.headSha.isBlank()) viewModel.selectRepository(name.substringBefore('/'), name.substringAfter('/'))
            }
        )
    }
    if (branchMenu) {
        LaunchedEffect(viewModel, loading, state.error) {
            if (!loading && state.error == null) viewModel.onBranchPickerOpened()
        }
        GitHubWorkspacePicker(
            title = "Choose branch", searchLabel = "Find branch", choices = state.branches,
            selected = state.selection?.ref, loading = loading, error = state.error, more = state.moreBranches,
            onLoadMore = viewModel::moreBranches, onRetry = viewModel::onBranchPickerOpened,
            onDismiss = { branchMenu = false },
            onSelect = { branch ->
                branchMenu = false
                if (branch != state.selection?.ref || state.headSha.isBlank()) viewModel.selectBranch(branch)
            }
        )
    }
}

private fun JsonObject.startupText(name: String): String = (this[name] as? JsonPrimitive)?.content.orEmpty()
