package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.studio.mesh.LinkEditor
import dev.chungjungsoo.gptmobile.studio.mesh.LinkPlan
import dev.chungjungsoo.gptmobile.studio.mesh.direct
import dev.chungjungsoo.gptmobile.studio.mesh.sceneBrief
import kotlin.math.roundToInt

@Composable
private fun LinkOptions(current: String, vararg options: Pair<String, String>, choose: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        color = scheme.surfaceContainerLow,
        border = BorderStroke(1.dp, scheme.outlineVariant),
        shape = RoundedCornerShape(13.dp)
    ) {
        Row(Modifier.fillMaxWidth().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            options.forEach { (value, title) ->
                val active = current == value
                Surface(
                    onClick = { choose(value) },
                    shape = RoundedCornerShape(10.dp),
                    color = if (active) scheme.primaryContainer else scheme.surfaceContainerLow,
                    contentColor = if (active) scheme.onPrimaryContainer else scheme.onSurface,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics { selected = active }
                ) {
                    Column(Modifier.padding(4.dp), verticalArrangement = Arrangement.Center) {
                        Text(title, Modifier.fillMaxWidth(), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun LinkToggle(title: String, note: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
            LinkNote(note)
        }
        Switch(checked, onCheckedChange = null)
    }
}

@Composable
private fun LinkNumber(label: String, value: Int, missing: Int, digits: Int, change: (Int) -> Unit) {
    OutlinedTextField(
        value = if (value == missing) "" else value.toString(),
        onValueChange = {
            if (it.length <= digits && it.all { c -> c in '0'..'9' }) change(it.toIntOrNull() ?: missing)
        },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp)
    )
}

@Composable
internal fun LinkDirections(plan: LinkPlan, editor: LinkEditor, change: (LinkPlan) -> Unit) {
    val chat = LocalLinkConversation.current
    var input by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    val suggestion = chat?.answer
    val draft = chat?.draft
    LinkPanel {
        Text("Scene direction", fontWeight = FontWeight.Bold)
        LinkNote("Try “Optimize for VR, make it 120 cm tall, place on selection and rotate 30 degrees”.")
        OutlinedTextField(
            value = input,
            onValueChange = {
                input = it.take(500)
                result = ""
            },
            modifier = Modifier.fillMaxWidth().testTag("mesh.link.direction"),
            minLines = 2,
            maxLines = 6,
            shape = RoundedCornerShape(12.dp),
            label = { Text("Describe your edit") }
        )
        if (suggestion != null) {
            TextButton(onClick = {
                input = suggestion
                result = ""
            }) { Text("Load latest /nexus reply") }
        }
        Row(Modifier.fillMaxWidth()) {
            TextButton(
                enabled = input.isNotBlank(),
                onClick = {
                    val updated = plan.direct(input, editor)
                    if (updated != null) {
                        change(updated)
                        result = "Draft updated. Check the settings above before sending."
                    } else {
                        result = "No changes applied. Use one command per setting, separated by commas. Select an actor on the PC before using selection."
                    }
                }
            ) { Text("Apply to plan") }
            if (draft != null) {
                TextButton(onClick = { draft(sceneBrief(input)) }, enabled = input.isNotBlank()) { Text("Draft with AI") }
            }
        }
        if (result.isNotBlank()) LinkNote(result)
        if (draft != null) {
            LinkNote("Draft with AI puts your direction and a command guide into this chat. Send it yourself, then reopen Nexus Link to load the reply. The GLB and project details stay out of the draft.")
        }
        var help by remember { mutableStateOf(false) }
        TextButton(onClick = { help = !help }) { Text(if (help) "Hide commands" else "Supported commands") }
        if (help) LinkNote("Desktop, VR or mobile · 120 cm · box collision, hull collision or no collision · place on selection, place at origin, replace selection or import only · rotate 30 degrees · roughness 40% on slot 0 or preserve roughness · turntable, dolly or no shot.")
    }
}

@Composable
private fun LinkMaterials(plan: LinkPlan, change: (LinkPlan) -> Unit) {
    LinkPanel {
        LinkToggle("Override roughness", "Edit a material copy. Keep shared masters intact.", plan.roughness != -1) {
            change(plan.copy(roughness = if (it) 50 else -1, slot = -1))
        }
        if (plan.roughness >= 0) {
            Text(plan.surface, style = MaterialTheme.typography.labelLarge)
            Slider(
                value = plan.roughness.toFloat(),
                onValueChange = { change(plan.copy(roughness = it.roundToInt())) },
                valueRange = 0f..100f,
                modifier = Modifier.semantics { contentDescription = "Roughness percentage" }
            )
            LinkNumber("Material slot · 0–255, blank for all", plan.slot, -1, 3) { change(plan.copy(slot = it)) }
        }
    }
}

@Composable
private fun LinkPlacement(plan: LinkPlan, editor: LinkEditor, change: (LinkPlan) -> Unit) {
    LinkToggle("Place in level", if (plan.placement == "none") "Off · Import into the Content Browser only." else "One actor · ${editor.level}", plan.placement != "none") {
        change(
            plan.copy(
                placement = if (!it) {
                    "none"
                } else if (editor.selection.isBlank()) {
                    "origin"
                } else {
                    "surface"
                },
                shot = "none",
                yaw = 0
            )
        )
    }
    if (plan.placement == "none") return
    LinkPanel {
        LinkOptions(plan.placement, "surface" to "Surface", "origin" to "Origin", "replace" to "Replace") {
            change(plan.copy(placement = it))
        }
        LinkNote(
            when (plan.placement) {
                "surface" -> "Place on top of the selected surface."
                "origin" -> "Place at the world origin."
                else -> "Swap the mesh on the selected static mesh actor. Review its overrides on the PC."
            }
        )
        LinkPair("Yaw", "${plan.yaw}°")
        Slider(
            value = plan.yaw.toFloat(),
            onValueChange = { change(plan.copy(yaw = it.roundToInt())) },
            valueRange = -180f..180f,
            modifier = Modifier.semantics { contentDescription = "Yaw in degrees" }
        )
        HorizontalDivider()
        LinkTitle("Cinematic camera")
        LinkOptions(plan.shot, "none" to "Off", "turntable" to "Turntable", "dolly" to "Dolly") {
            change(plan.copy(shot = it))
        }
        if (plan.shot != "none") LinkNote("Create a new 6-second sequence at 24 fps. Rendering is a separate step on the PC.")
    }
}

@Composable
internal fun LinkControls(state: NexusLinkPresenter) {
    val editor = state.editor ?: return
    val plan = state.plan ?: return
    val edit: (LinkPlan) -> Unit = { state.plan = it }
    LinkPanel {
        LinkProject(editor)
        LinkPair("Destination", "/Game/Nexus/Imports")
        LinkPair("Workstation", "${state.pc?.label} · UE ${editor.engine}")
    }
    OutlinedTextField(
        value = plan.name,
        onValueChange = { edit(plan.copy(name = it.take(48))) },
        label = { Text("Unreal asset name") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp)
    )
    LinkTitle("Target platform")
    LinkOptions(plan.target, "desktop" to "Desktop", "vr" to "VR", "mobile" to "Mobile") { edit(plan.copy(target = it)) }
    LinkPanel {
        LinkPair("Geometry", plan.geometry)
        if (plan.target == "desktop") LinkNote("Nanite depends on material and renderer support. Check the editor report after import.")
        LinkNumber("Height in cm", plan.heightCm, 0, 5) { edit(plan.copy(heightCm = it)) }
        LinkTitle("Collision")
        LinkOptions(plan.collision, "hulls" to "Simple hull", "box" to "Box", "none" to "None") { edit(plan.copy(collision = it)) }
    }
    LinkPlacement(plan, editor, edit)
    LinkMaterials(plan, edit)
    LinkToggle("Compare in Unreal", "Allow before and after viewport stills on this PC. Other scene content can appear in the images.", plan.capture) {
        edit(plan.copy(capture = it))
    }
    LinkDirections(plan, editor, edit)
    val warning = plan.warning(editor)
    if (warning != null) LinkNote(warning, warning = true)
    LinkMainAction("Review changes", Icons.AutoMirrored.Rounded.ArrowForward, warning == null && !state.busy, "mesh.link.review", state::review)
}
