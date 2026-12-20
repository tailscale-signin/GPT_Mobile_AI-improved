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
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = if (selected) colors.primaryContainer else colors.surfaceContainer,
        border = BorderStroke(1.dp, if (selected) colors.primary else colors.outlineVariant)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = 6.dp)) {
            Row(
                Modifier.weight(1f).heightIn(min = 60.dp).testTag(tag)
                    .toggleable(value = selected, enabled = enabled && !locked, role = Role.Switch, onValueChange = onChanged)
                    .padding(start = 16.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ThemeIcon(Icons.Rounded.Lock, null, modifier = Modifier.size(20.dp))
                Column(Modifier.weight(1f)) {
                    Text("Privacy Mode", style = MaterialTheme.typography.titleSmall)
                    Text(
                        when {
                            locked -> "Locked for this chat"
                            selected -> "Verified routes only · Locks when saved"
                            else -> "Off for this chat"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("${tag}_scope")
                    )
                }
                Switch(checked = selected, enabled = enabled && !locked, onCheckedChange = null)
            }
            if (onSettings != null) {
                IconButton(onClick = onSettings, enabled = enabled, modifier = Modifier.testTag("${tag}_options")) {
                    ThemeIcon(Icons.Rounded.Settings, "Privacy options")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NewChatPrivacyOptions(onDismiss: () -> Unit) {
    PrivateConversationScreenProtection(true)
    FadingModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("Done") }
            PrivacyModePanel()
        }
    }
}
