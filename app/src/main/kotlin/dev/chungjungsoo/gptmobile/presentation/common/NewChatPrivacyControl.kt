package dev.chungjungsoo.gptmobile.presentation.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.presentation.ui.setting.PrivacyModePanel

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
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        color = if (selected) colors.primaryContainer else colors.surfaceContainer,
        border = BorderStroke(1.dp, if (selected) colors.primary else colors.outlineVariant)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (onSettings != null) {
                IconButton(onClick = onSettings, modifier = Modifier.size(48.dp).testTag("${tag}_options")) {
                    ThemeIcon(Icons.Rounded.Settings, "Privacy options", modifier = Modifier.size(19.dp))
                }
            }
            Row(
                Modifier.weight(1f, fill = false).heightIn(min = 48.dp).testTag(tag)
                    .toggleable(value = selected, enabled = enabled && !locked, role = Role.Switch, onValueChange = onChanged)
                    .padding(start = if (onSettings == null) 12.dp else 0.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (locked) ThemeIcon(Icons.Rounded.Lock, null, modifier = Modifier.size(16.dp))
                Text(
                    if (locked) "Privacy locked" else "Privacy Mode",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f, fill = false).testTag("${tag}_scope")
                )
                Switch(checked = selected, enabled = enabled && !locked, onCheckedChange = null)
            }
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NewChatPrivacyOptions(onDismiss: () -> Unit) {
    PrivateConversationScreenProtection(true)
    FadingModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Privacy options", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text("Done") }
            }
            PrivacyModePanel()
        }
    }
}
