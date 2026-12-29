package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import android.content.ActivityNotFoundException
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.studio.mesh.validTripoKey

private const val TRIPO_CONSOLE = "https://developers.tripo3d.ai/en/keys"

private enum class TripoAction { Overview, Edit, Remove }

@Composable
internal fun MeshTripoProfile(
    configured: Boolean,
    busy: Boolean,
    onSave: (String) -> Unit,
    onRemove: () -> Unit,
    onEditingChange: (Boolean) -> Unit = {}
) {
    val colors = MaterialTheme.colorScheme
    val browser = LocalUriHandler.current
    var noBrowser by remember { mutableStateOf(false) }
    var action by remember(configured) { mutableStateOf(if (configured) TripoAction.Overview else TripoAction.Edit) }
    // Keep the secret and its edit history out of saved instance state. Never prefill a stored key.
    val draft = remember(configured, action) { TextFieldState() }
    val valid = validTripoKey(draft.text.toString().trim())
    val invalid = draft.text.isNotEmpty() && !valid

    fun changeAction(next: TripoAction) {
        draft.clearText()
        action = next
        onEditingChange(next != TripoAction.Overview)
    }

    Surface(
        modifier = Modifier.fillMaxWidth().testTag("mesh.tripo.profile"),
        shape = RoundedCornerShape(18.dp),
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.primary.copy(alpha = .3f))
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(
                    Icons.Rounded.Cloud,
                    null,
                    Modifier.size(40.dp).background(colors.primaryContainer, RoundedCornerShape(13.dp)).padding(9.dp),
                    tint = colors.onPrimaryContainer
                )
                Column(Modifier.weight(1f)) {
                    Text("Tripo API", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("Direct connection · Paid cloud", style = MaterialTheme.typography.labelMedium, color = colors.primary)
                }
            }
            Text(
                when {
                    action == TripoAction.Remove -> "Remove this key? Unfinished jobs will lose tracking. Revoke the key separately in Tripo."
                    action == TripoAction.Overview -> "Key saved on this device. Saving does not verify it with Tripo."
                    configured -> "Submitted jobs stay linked to the original key. Re-enter that key to resume tracking. Tripo may still charge for unfinished jobs."
                    else -> "Save one encrypted key on this device. Saving won’t contact Tripo or start a job."
                },
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall
            )
            if (action == TripoAction.Edit) {
                OutlinedSecureTextField(
                    state = draft,
                    modifier = Modifier.fillMaxWidth().testTag("mesh.tripo.key"),
                    enabled = !busy,
                    textObfuscationMode = TextObfuscationMode.Hidden,
                    label = { Text(if (configured) "New Tripo API key" else "Tripo API key") },
                    shape = RoundedCornerShape(14.dp),
                    isError = invalid
                )
                if (invalid) Text("Enter the full Tripo key starting with tsk_.", style = MaterialTheme.typography.bodySmall, color = colors.error)
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                when (action) {
                    TripoAction.Overview -> {
                        OutlinedButton({ changeAction(TripoAction.Edit) }, Modifier.testTag("mesh.tripo.replace"), enabled = !busy) { Text("Replace key") }
                        TextButton({ changeAction(TripoAction.Remove) }, Modifier.testTag("mesh.tripo.remove"), enabled = !busy) { Text("Remove") }
                    }
                    TripoAction.Edit -> Button(
                        onClick = {
                            val key = draft.text.toString().trim()
                            if (!busy && validTripoKey(key)) {
                                if (configured) changeAction(TripoAction.Overview) else draft.clearText()
                                onSave(key)
                            }
                        },
                        modifier = Modifier.testTag("mesh.tripo.save"),
                        enabled = !busy && valid
                    ) { Text(if (configured) "Confirm replacement" else "Save key") }
                    TripoAction.Remove -> Button(
                        onClick = {
                            if (!busy && action == TripoAction.Remove) {
                                changeAction(TripoAction.Overview)
                                onRemove()
                            }
                        },
                        modifier = Modifier.testTag("mesh.tripo.confirmRemove"),
                        enabled = !busy,
                        colors = ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError)
                    ) { Text("Confirm removal") }
                }
                if (configured && action != TripoAction.Overview) {
                    TextButton(
                        onClick = { changeAction(TripoAction.Overview) },
                        modifier = Modifier.testTag("mesh.tripo.cancel"),
                        enabled = !busy
                    ) { Text("Cancel") }
                }
                if (action != TripoAction.Remove) {
                    TextButton(
                        onClick = {
                            noBrowser = try {
                                browser.openUri(TRIPO_CONSOLE)
                                false
                            } catch (_: ActivityNotFoundException) {
                                true
                            } catch (_: IllegalArgumentException) {
                                true
                            } catch (_: SecurityException) {
                                true
                            }
                        },
                        modifier = Modifier.testTag("mesh.tripo.console"),
                        enabled = !busy
                    ) { Text("Open Tripo keys") }
                }
            }
            if (noBrowser) Text("Open $TRIPO_CONSOLE in a browser.", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
    }
}
