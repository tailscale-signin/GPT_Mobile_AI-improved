package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioForm
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioQuickButton
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioQuickPopup
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioSession
import dev.chungjungsoo.gptmobile.studio.StudioPolicy

/** Shares the real text field and anchor. The intelligence popup owns the editor keys only while it is open. */
@Composable
internal fun StudioComposerControl(
    input: TextFieldState,
    session: StudioSession,
    privateMode: Boolean,
    form: () -> StudioForm
) {
    val anchor = LocalComposerOverlayAnchor.current ?: return
    val keyword by remember(input) { derivedStateOf { StudioPolicy.showImageSettings(input.text.toString()) } }
    var requested by remember(session, input, privateMode) { mutableStateOf(false) }
    val expanded = requested && keyword && !anchor.open && session.sheet == null
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { requested = false }
    LaunchedEffect(expanded) {
        if (!expanded) requested = false
    }
    StudioQuickButton(keyword, expanded, onClick = {
        if (keyword && !anchor.open) requested = !requested
    })
    // Evaluate the draft only while settings are visible. Keep the final frame during exit.
    val last = remember(session, privateMode) { mutableStateOf(StudioForm()) }
    val projection = if (expanded) form() else last.value
    if (expanded) SideEffect { last.value = projection.copy(prompt = "", references = List(projection.references.size) { "" }, parent = null, mask = null) }
    StudioQuickPopup(
        anchor = anchor,
        expanded = expanded,
        form = projection,
        session = session,
        privateMode = privateMode,
        onChange = session.composer::configure,
        onDismiss = { requested = false }
    )
}

@Composable
internal fun StudioPromptStatus(label: String, onCancel: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        Modifier.fillMaxWidth().padding(bottom = 8.dp).testTag("studio.editingPrompt"),
        shape = RoundedCornerShape(18.dp),
        color = colors.primary.copy(alpha = .10f),
        contentColor = colors.onSurface
    ) {
        Row(Modifier.padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Edit, null, tint = colors.primary)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp)) {
                Text("Editing prompt", style = MaterialTheme.typography.bodyMedium)
                Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            IconButton(onClick = onCancel) { Icon(Icons.Rounded.Close, "Cancel prompt edit") }
        }
    }
}
