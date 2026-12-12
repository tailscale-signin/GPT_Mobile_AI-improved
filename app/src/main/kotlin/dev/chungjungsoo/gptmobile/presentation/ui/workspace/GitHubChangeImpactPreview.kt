package dev.chungjungsoo.gptmobile.presentation.ui.workspace

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chungjungsoo.gptmobile.data.github.GitHubChangeImpact
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.github.RepositoryMapRepository
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal data class ChangeImpactSelection(val context: GitHubConversationContext, val paths: List<String>)
internal data class ChangeImpactState(val selection: ChangeImpactSelection? = null, val busy: Boolean = false, val result: GitHubChangeImpact? = null, val error: String? = null)

@HiltViewModel
class GitHubChangeImpactViewModel @Inject constructor(private val maps: RepositoryMapRepository) : ViewModel() {
    private val mutable = MutableStateFlow(ChangeImpactState())
    internal val state = mutable.asStateFlow()
    private var pending: Job? = null
    private var generation = 0L

    internal fun bind(selection: ChangeImpactSelection) {
        if (mutable.value.selection == selection) return
        generation++
        pending?.cancel()
        mutable.value = ChangeImpactState(selection)
    }

    internal fun inspect(selection: ChangeImpactSelection, source: String) {
        if (mutable.value.selection != selection || mutable.value.busy || source !in setOf("phone", "gateway")) return
        val epoch = ++generation
        mutable.value = ChangeImpactState(selection, busy = true)
        pending = viewModelScope.launch {
            try {
                val response = withTimeout(30_000) {
                    maps.executeForMap(
                        selection.context,
                        buildJsonObject {
                            put("action", "impact")
                            put("map_source", source)
                            put("paths", JsonArray(selection.paths.map(::JsonPrimitive)))
                            put("depth", 3)
                            put("budget_bytes", 32000)
                        }
                    )
                }
                val result = GitHubChangeImpact.project(response.result, "${selection.context.owner}/${selection.context.repo}", selection.context.commitSha, selection.paths)
                if (epoch == generation && mutable.value.selection == selection) mutable.value = ChangeImpactState(selection, result = result)
            } catch (cancelled: CancellationException) {
                if (epoch == generation && mutable.value.selection == selection) mutable.value = ChangeImpactState(selection, error = "Impact inspection stopped. The proposal is retained; you can inspect it again.")
                throw cancelled
            } catch (failure: Exception) {
                if (epoch == generation && mutable.value.selection == selection) mutable.value = ChangeImpactState(selection, error = failure.message?.take(600) ?: "Impact evidence is unavailable. Check the selected repository map and connection.")
            }
        }
    }
}

@Composable
internal fun GitHubChangeImpactPreview(context: GitHubConversationContext, proposal: GitHubReview, model: GitHubChangeImpactViewModel = hiltViewModel()) {
    val paths = proposal.files.filter { it.changed }.map { it.path }.distinct().sorted()
    if (paths.isEmpty() || proposal.connectionUid != context.connectionUid || !proposal.owner.equals(context.owner, true) || !proposal.repo.equals(context.repo, true)) return
    val selection = ChangeImpactSelection(context.copy(ref = proposal.branch, commitSha = proposal.head), paths.take(20))
    val state by model.state.collectAsStateWithLifecycle()
    LaunchedEffect(selection) { model.bind(selection) }
    val bound = state.takeIf { it.selection == selection }
    WorkspaceCard("What could this change affect?") {
        Text("Inspect dependencies and test candidates for ${selection.paths.size} paths at ${proposal.head.take(12)}.", style = MaterialTheme.typography.bodySmall)
        if (paths.size > 20) Text("This bounded preview covers the first 20 of ${paths.size} changed paths. Use smaller proposals or the repository map to inspect the remaining paths.", style = MaterialTheme.typography.bodySmall)
        if (proposal.stale) Text("The branch moved. Reconcile this proposal before inspecting its impact.", color = MaterialTheme.colorScheme.error)
        OutlinedButton(onClick = { model.inspect(selection, "phone") }, enabled = bound != null && !bound.busy && !proposal.stale) { Text("Inspect phone map") }
        OutlinedButton(onClick = { model.inspect(selection, "gateway") }, enabled = bound != null && !bound.busy && !proposal.stale) { Text("Inspect Gateway map and compiler evidence") }
        if (bound?.busy == true) LinearProgressIndicator(Modifier.fillMaxWidth())
        bound?.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        bound?.result?.let { impact ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("${impact.paths.size} retained paths · ${impact.paths.count { it.test }} test candidates", style = MaterialTheme.typography.titleSmall)
                Text(if (impact.coverageComplete) "Indexed source coverage is complete for this map." else "Source or relationship coverage is partial. Additional dependencies may exist.", style = MaterialTheme.typography.bodySmall)
                if (impact.truncated) Text("The bounded result omitted additional relationships. Narrow the proposal or inspect individual paths.")
                if (impact.missingPaths.isNotEmpty()) Text("Not indexed: ${impact.missingPaths.joinToString()}")
                Text(impact.limitation, style = MaterialTheme.typography.bodySmall)
                dev.chungjungsoo.gptmobile.presentation.common.DetailsSection("Why these files?") {
                    impact.paths.forEach { path ->
                        Text(path.path, style = MaterialTheme.typography.labelLarge)
                        Text(path.reason, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
