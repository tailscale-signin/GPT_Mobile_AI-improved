package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.chungjungsoo.gptmobile.data.github.GitHubChatProfileOverride

/** An existing profile opt-out stays off until the user explicitly restores it. */
@Composable
internal fun GitHubProfileToolAccess(value: GitHubChatProfileOverride, enabled: Boolean, onChange: (GitHubChatProfileOverride) -> Unit) {
    if (value.githubTools) {
        Text("GitHub tools are available for this conversation’s task.", style = MaterialTheme.typography.bodySmall)
    } else {
        Text("GitHub access is off for this AI profile.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        OutlinedButton(onClick = { onChange(value.copy(githubTools = true)) }, enabled = enabled, modifier = Modifier.testTag("github_restore_profile_access")) {
            Text("Restore GitHub access")
        }
    }
}
