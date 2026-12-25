package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.BuildConfig

@Composable
internal fun ReleaseReadinessCard(state: GitHubBuildsState, onInspect: () -> Unit, onUseLatest: () -> Unit) {
    val candidate = state.candidate
    val uri = LocalUriHandler.current
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Release readiness", style = MaterialTheme.typography.titleMedium)
            Text("Installed ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · ${BuildConfig.BUILD_TYPE} · source ${BuildConfig.APP_COMMIT}", style = MaterialTheme.typography.bodySmall)
            Text("Pin a candidate from ${state.branch} to inspect delivery progress. The pin lasts for this visit and stays fixed when the branch changes.", style = MaterialTheme.typography.bodySmall)
            if (state.candidateLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
            state.candidateError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            candidate?.let {
                Text("Candidate ${it.commitSha.take(12)} · checked ${java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(it.observedAt))}", style = MaterialTheme.typography.labelSmall)
                if (!it.current) {
                    Text("The branch changed or moved during inspection. This card still describes the pinned revision. Review the latest changes before choosing a new candidate.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                releaseReadinessSteps(it, state.releases.builds + state.workflows.builds, BuildConfig.APP_SOURCE_REPOSITORY, BuildConfig.APP_COMMIT).forEach { step ->
                    Column {
                        Text(step.title, style = MaterialTheme.typography.labelLarge)
                        Text(step.detail, style = MaterialTheme.typography.bodySmall)
                    }
                }
                TextButton(onClick = { uri.openUri("https://github.com/${it.repository}/commit/${it.commitSha}/checks") }) { Text("Open candidate checks") }
            }
            OutlinedButton(onClick = onInspect, enabled = !state.candidateLoading && state.branch.isNotBlank()) {
                Text(if (candidate == null) "Pin current branch and check" else "Refresh pinned candidate")
            }
            if (candidate != null && !candidate.current) {
                TextButton(onClick = onUseLatest, enabled = !state.candidateLoading) { Text("Use latest branch as candidate") }
            }
            Text("This view observes source, checks and delivery. Existing review, signing, provenance and release gates remain required.", style = MaterialTheme.typography.labelSmall)
        }
    }
}
