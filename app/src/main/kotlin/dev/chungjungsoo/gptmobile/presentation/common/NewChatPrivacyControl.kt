package dev.chungjungsoo.gptmobile.presentation.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyCategory
import dev.chungjungsoo.gptmobile.presentation.ui.setting.PrivacyModeViewModel
import dev.chungjungsoo.gptmobile.presentation.ui.setting.PrivateTermsEditor

/** One accessible switch for this draft. Settings change the default for future drafts. */
@Composable
internal fun NewChatPrivacyControl(
    selected: Boolean,
    enabled: Boolean,
    onChanged: (Boolean) -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
    locked: Boolean = false,
    onSettings: (() -> Unit)? = null
) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        if (onSettings != null) {
            IconButton(onClick = onSettings, modifier = Modifier.size(48.dp).testTag("${tag}_options")) {
                ThemeIcon(Icons.Rounded.Settings, "Privacy options", modifier = Modifier.size(16.dp))
            }
        }
        Row(
            Modifier.heightIn(min = 48.dp).testTag(tag)
                .toggleable(value = selected, enabled = enabled && !locked, role = Role.Switch, onValueChange = onChanged),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (locked) ThemeIcon(Icons.Rounded.Lock, null, modifier = Modifier.size(14.dp))
            Text(
                if (locked) "Privacy locked" else "Privacy Mode",
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.testTag("${tag}_scope")
            )
            Switch(
                checked = selected,
                enabled = enabled && !locked,
                onCheckedChange = null,
                modifier = Modifier.graphicsLayer {
                    scaleX = 0.8f
                    scaleY = 0.8f
                }
            )
        }
    }
}

/** The switch stays in the composer's measured column, directly above the Send action. */
@Composable
internal fun ComposerPrivacyControl(
    selected: Boolean,
    locked: Boolean,
    enabled: Boolean,
    onChanged: (Boolean) -> Unit,
    onNewPrivateChat: (() -> Unit)? = null
) {
    var options by rememberSaveable { mutableStateOf(false) }
    if (options) NewChatPrivacyOptions { options = false }
    if (onNewPrivateChat != null && !locked) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { options = true }, modifier = Modifier.size(48.dp).testTag("chat_privacy_options")) {
                ThemeIcon(Icons.Rounded.Settings, "Privacy options", modifier = Modifier.size(19.dp))
            }
            TextButton(onClick = onNewPrivateChat, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp).testTag("chat_start_private")) {
                Text("Start private chat", style = MaterialTheme.typography.labelLarge)
            }
        }
    } else {
        NewChatPrivacyControl(
            selected = selected || locked,
            enabled = enabled,
            onChanged = onChanged,
            tag = "chat_startup_privacy",
            locked = locked,
            onSettings = { options = true }
        )
    }
}

@Composable
internal fun NewChatPrivacyOptions(onDismiss: () -> Unit) {
    val viewModel: PrivacyModeViewModel = hiltViewModel()
    PrivateConversationScreenProtection(true)
    val state by viewModel.state.collectAsStateWithLifecycle()
    val updates by viewModel.updates.collectAsStateWithLifecycle()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Privacy options") },
        text = {
            Column(
                Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text("Choose what Privacy Mode hides before sending.", style = MaterialTheme.typography.bodySmall)
                PrivacyCategory.entries.forEach { category ->
                    val checked = category in state.categories
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .testTag("privacy_option_${category.name}")
                            .toggleable(value = checked, role = Role.Checkbox) { viewModel.setCategory(category, it) },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Checkbox(checked = checked, onCheckedChange = null)
                        Column(Modifier.weight(1f)) {
                            Text(category.title, style = MaterialTheme.typography.titleSmall)
                            Text(category.description, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (category == PrivacyCategory.CUSTOM && checked) {
                        PrivateTermsEditor(viewModel)
                    }
                }
                if (updates.saving) Text("Saving…", style = MaterialTheme.typography.bodySmall)
                if (updates.failed) {
                    TextButton(onClick = viewModel::retrySaving) { Text("Retry saving privacy options") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}
