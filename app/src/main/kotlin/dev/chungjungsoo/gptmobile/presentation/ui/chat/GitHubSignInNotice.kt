package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionType
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.presentation.common.AppGlassSurface
import dev.chungjungsoo.gptmobile.presentation.ui.setting.ToolConnectionsViewModel

internal class GitHubAttachmentReminder(val draft: String, val attach: (android.net.Uri) -> Unit, val sendWithoutFile: () -> Unit)

private val attachedFile = Regex(
    """\b(?:the\s+)?(?:attached|uploaded|enclosed)\s+(?:(?:diagnostic|debug|crash|app|error|log)\s+){0,2}(?:logs?|files?|bundles?|archives?|screenshots?|images?|zips?|patch(?:es)?|reports?|diagnostics?)\b|\b(?:i(?:'ve| have)?|we(?:'ve| have)?)\s+(?:attached|uploaded)\b|\b(?:this|the)\s+attachment\b|\b(?:logs?|files?|bundles?|archives?|screenshots?|zips?|reports?|diagnostics?)\s+(?:(?:is|are)\s+)?attached\b""",
    RegexOption.IGNORE_CASE
)
private val thisFile = Regex(
    """\b(?:analy[sz]e|inspect|check|read|review|open|examine|debug|look at|go through|unpack)\s+(?:this|these)\s+(?:(?:diagnostic|debug|crash|app|error|log)\s+){0,2}(?:logs?|files?|bundles?|archives?|screenshots?|zips?|reports?|diagnostics?)\b""",
    RegexOption.IGNORE_CASE
)

private val suppliedEvidence = Regex(
    """\b(?:in|from|on|to)\s+(?:the\s+)?(?:issue|pr|pull request|previous|earlier|commit|repository|repo)\b|#\d+|\b(?:previous|earlier|above|pasted)\b|\bHTTP\s+\d{3}\b|\b\w+(?:Exception|Error)\b|:[ \t]*\S|\d{2}:\d{2}""",
    RegexOption.IGNORE_CASE
)
private val otherSource = Regex(
    """[/\\#=]|\b(?:ci|workflow|actions|job|run|commit|repository|repo|branch|pr|below)\b|\w+\.\w+""",
    RegexOption.IGNORE_CASE
)

/** A short follow-up instruction can span lines. Ignore inline evidence and references to repository files. */
internal fun mentionsMissingGitHubAttachment(draft: String): Boolean {
    if (draft.length > 600) return false
    val text = draft.trim()
    if ("://" in text || "~~~" in text || '`' in text || suppliedEvidence.containsMatchIn(text)) return false
    if (attachedFile.containsMatchIn(text)) return true
    return thisFile.containsMatchIn(text) && !otherSource.containsMatchIn(text)
}

@Composable
internal fun GitHubMissingAttachmentNotice(onAttach: () -> Unit, onKeep: () -> Unit, onSend: () -> Unit) {
    AppGlassSurface(Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag("github_missing_attachment")) {
        Column(Modifier.padding(12.dp)) {
            Text("No file attached", style = MaterialTheme.typography.titleSmall)
            Text("Attach the file or paste the relevant lines. Remove any secrets first.", style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onAttach) { Text("Attach file") }
                TextButton(onClick = onKeep) { Text("Keep draft") }
                TextButton(onClick = onSend) { Text("Send without file") }
            }
        }
    }
}

@Composable
internal fun GitHubWriteNotice(conversation: ChatViewModel, workspace: GitHubConversationContext, onManage: () -> Unit) {
    val block by remember(conversation, workspace.connectionUid) {
        conversation.gitHubWriteBlock(workspace.connectionUid)
    }.collectAsStateWithLifecycle(initialValue = null)
    val denied = block ?: return
    val browser = LocalUriHandler.current
    GitHubWriteRecovery("${workspace.owner}/${workspace.repo}", workspace.ref, denied.origin, onManage, denied.reason) { browser.openUri(it) }
}

// No owner, ref, repository, token or other workspace input goes to the browser.
// GitHub's template cannot select a repository. The user makes that choice on GitHub.
private const val TOKEN_TEMPLATE = "https://github.com/settings/personal-access-tokens/new?name=Nexus+AI&contents=write&issues=write&pull_requests=write"

@Composable
internal fun GitHubWriteRecovery(repository: String, ref: String, origin: String?, onManage: () -> Unit, reason: String, open: (String) -> Unit) {
    var browserFailed by remember(origin) { mutableStateOf(false) }
    AppGlassSurface(Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag("github_writes_paused")) {
        Column(Modifier.padding(12.dp)) {
            Text("GitHub writes paused · $ref", style = MaterialTheme.typography.titleSmall)
            Text(
                "$reason Reading can continue. Create a fine-grained token for $repository only. Give Contents, Issues and Pull requests read and write access. Replace the token in Manage connections, verify access, then revoke the old token.",
                style = MaterialTheme.typography.bodySmall
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (origin == "https://github.com") {
                    TextButton(onClick = {
                        browserFailed = runCatching { open(TOKEN_TEMPLATE) }.isFailure
                    }) { Text("Create token on GitHub") }
                }
                TextButton(onClick = onManage) { Text("Manage connections") }
            }
            if (browserFailed) {
                Text("Open GitHub Settings in a browser and choose Developer settings, then Fine-grained tokens.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** What a GitHub account would have changed about a read that ran without one. */
internal enum class GitHubSignInReason { LIMIT, ACCOUNT }

internal data class GitHubSignInNeed(val runId: String, val reason: GitHubSignInReason)

private const val GITHUB_LIMIT_WINDOW_MILLIS = 60 * 60 * 1000L

/**
 * The newest run that read GitHub without an account and was stopped for that reason.
 *
 * GitHub counts reads without an account per hour, so an older limit has already ended.
 */
internal fun gitHubSignInNeed(events: Collection<ToolEvent>, nowMillis: Long): GitHubSignInNeed? {
    val reads = events.filter { event ->
        val tool = event.toolName.substringBefore("__")
        event.connectionUidSnapshot == null && (tool.startsWith("github_") || tool == "repository_graph")
    }
    val runId = reads.maxByOrNull { it.startedAt ?: 0L }?.runId ?: return null
    val failures = reads.filter { it.runId == runId && it.isError }.sortedByDescending(ToolEvent::sequence)
    return failures.firstNotNullOfOrNull { event ->
        val evidence = listOfNotNull(event.error, event.result?.take(32_768)).joinToString("\n")
        when {
            "GITHUB_PRIMARY_RATE_LIMITED" in evidence ->
                GitHubSignInReason.LIMIT.takeIf { nowMillis - (event.completedAt ?: event.startedAt ?: 0L) < GITHUB_LIMIT_WINDOW_MILLIS }

            // GitHub itself asked for an account. A grant that the user refused carries no HTTP status.
            "AUTH_REQUIRED" in evidence && "HTTP 401" in evidence -> GitHubSignInReason.ACCOUNT

            else -> null
        }
    }?.let { GitHubSignInNeed(runId, it) }
}

/** Reads only what the chat already holds. An account that is connected meanwhile removes the notice. */
@Composable
internal fun ChatGitHubSignIn(conversation: ChatViewModel, connections: List<ToolConnection>, accounts: Lazy<ToolConnectionsViewModel>, onSignIn: () -> Unit) {
    val events by conversation.toolEventsByRun.collectAsStateWithLifecycle()
    val need = remember(events) { gitHubSignInNeed(events.values.flatten(), System.currentTimeMillis()) } ?: return
    if (connections.any { it.type == ToolConnectionType.GITHUB && !it.secretRef.isNullOrBlank() }) return
    // Resolve the activity-owned account manager only for an actionable anonymous read.
    val state by accounts.value.uiState.collectAsStateWithLifecycle()
    if (!state.accountsLoaded || state.gitHubAccounts.isNotEmpty() || state.connections.any { it.type == ToolConnectionType.GITHUB && !it.secretRef.isNullOrBlank() }) return
    GitHubSignInNotice(need, onSignIn)
}

/** Offers the existing GitHub sign-in once per run. Nothing is shown while an account is connected. */
@Composable
internal fun GitHubSignInNotice(events: Collection<ToolEvent>, connected: Boolean, onSignIn: () -> Unit) {
    if (connected) return
    val need = remember(events) { gitHubSignInNeed(events, System.currentTimeMillis()) } ?: return
    GitHubSignInNotice(need, onSignIn)
}

@Composable
private fun GitHubSignInNotice(need: GitHubSignInNeed, onSignIn: () -> Unit) {
    var declinedRun by rememberSaveable { mutableStateOf<String?>(null) }
    if (declinedRun == need.runId) return
    AppGlassSurface(Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag("github_sign_in_notice")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                stringResource(if (need.reason == GitHubSignInReason.LIMIT) R.string.github_sign_in_limit_title else R.string.github_sign_in_account_title),
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                stringResource(if (need.reason == GitHubSignInReason.LIMIT) R.string.github_sign_in_limit_message else R.string.github_sign_in_account_message),
                style = MaterialTheme.typography.bodySmall
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onSignIn) { Text(stringResource(R.string.github_sign_in_action)) }
                TextButton(onClick = { declinedRun = need.runId }) { Text(stringResource(R.string.github_sign_in_decline)) }
            }
        }
    }
}
