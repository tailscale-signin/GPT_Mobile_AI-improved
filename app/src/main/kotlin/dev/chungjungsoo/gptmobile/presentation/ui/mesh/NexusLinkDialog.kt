package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import android.content.pm.PackageManager
import android.os.Build
import android.util.LruCache
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.ViewInAr
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.studio.StudioPreferences
import dev.chungjungsoo.gptmobile.studio.mesh.LinkEditor
import dev.chungjungsoo.gptmobile.studio.mesh.LinkTransfer
import dev.chungjungsoo.gptmobile.studio.mesh.MeshRecord
import java.util.Locale

internal class LinkConversation(val answer: String?, val draft: ((String) -> Unit)?)
internal val LocalLinkConversation = staticCompositionLocalOf<LinkConversation?> { null }
private val linkShape = RoundedCornerShape(17.dp)
private val mint: Color
    @Composable get() = if (MaterialTheme.colorScheme.surface.luminance() < .35f) Color(0xFF83E8DB) else Color(0xFF00685E)

@Composable
internal fun LinkEntry(session: MeshSession, row: MeshRecord, inline: Boolean = false) {
    if (session.privateMode || row.phase != "done" || row.file != "model.glb") return
    val prefs = StudioPreferences.observe()
    if (!prefs.isLoaded || !prefs.meshEnabled || !prefs.linkEnabled) return
    val client = session.nexus ?: return
    if (client.protection.collectAsState().value.enabled) return
    if (inline) {
        TextButton(
            onClick = { session.link(row) },
            enabled = !session.busy && !session.visible,
            modifier = Modifier.testTag("mesh.link.inline")
        ) {
            Icon(Icons.Rounded.Computer, null, Modifier.size(18.dp))
            Text("Send to Unreal", Modifier.padding(start = 8.dp))
        }
    } else {
        LinkMainAction("Send to Unreal", Icons.AutoMirrored.Rounded.Send, !session.busy, "mesh.link.open") { session.link(row) }
    }
}

@Composable
internal fun LinkMainAction(label: String, icon: ImageVector, enabled: Boolean, tag: String, action: () -> Unit) {
    Button(
        onClick = action,
        modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).testTag(tag),
        shape = RoundedCornerShape(14.dp),
        enabled = enabled
    ) {
        Icon(icon, null, Modifier.size(19.dp))
        Text(label, Modifier.padding(start = 10.dp), fontWeight = FontWeight.Bold)
    }
}

@Composable
internal fun LinkPanel(content: @Composable ColumnScope.() -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = linkShape,
        color = scheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = .6f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
internal fun LinkNote(value: String, warning: Boolean = false) {
    Text(
        value,
        style = MaterialTheme.typography.bodyMedium,
        color = if (warning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
internal fun LinkTitle(value: String) {
    Text(value.uppercase(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, fontFamily = FontFamily.Monospace)
}

@Composable
internal fun LinkStatus(value: String) {
    Text(
        value,
        Modifier.background(mint.copy(alpha = .12f), RoundedCornerShape(7.dp)).padding(horizontal = 9.dp, vertical = 6.dp),
        fontFamily = FontFamily.Monospace,
        color = mint,
        style = MaterialTheme.typography.labelMedium
    )
}

@Composable
internal fun LinkPair(name: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.weight(.4f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(.6f), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, textAlign = TextAlign.End)
    }
}

@Composable
internal fun LinkProject(editor: LinkEditor) {
    LinkPair("Project", "${editor.project} · ${editor.level}")
    LinkPair("Selection", editor.selection.ifBlank { "None" })
}

internal fun linkSize(bytes: Int): String = String.format(Locale.getDefault(), "%.2f MiB GLB", bytes / 1048576.0)

@Composable
private fun LinkAsset(session: MeshSession, row: MeshRecord, state: NexusLinkPresenter) {
    val thumb = galleryThumbnail(session.store, row, remember { LruCache(1) })
    val size = state.source?.bytes ?: state.job?.bytes
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
            if (thumb != null) Image(thumb.image, null) else Icon(Icons.Rounded.ViewInAr, null)
        }
        Column(Modifier.weight(1f)) {
            Text(row.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (size != null) LinkNote(linkSize(size))
        }
        LinkStatus(row.id.take(6).uppercase())
    }
}

@Composable
private fun LinkConnections(state: NexusLinkPresenter) {
    state.source?.let { model ->
        LinkPanel {
            LinkPair("Triangles", "%,d".format(model.info.triangles))
            LinkPair("Materials", model.info.materials.toString())
            LinkPair("File height", "%.2f m".format(model.info.height))
        }
    }
    LinkTitle("Paired workstations")
    state.choices.forEach { pc ->
        Surface(
            onClick = { state.connect(pc) },
            shape = linkShape,
            enabled = !state.busy,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth().testTag("mesh.link.pc")
        ) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Rounded.Computer, null, tint = mint)
                Column(Modifier.weight(1f)) {
                    Text(pc.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text("Check active editor", style = MaterialTheme.typography.bodySmall)
                }
                LinkStatus("Paired")
                Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(18.dp))
            }
        }
    }
    if (state.choices.isEmpty() && !state.busy) LinkNote("No paired Gateway found. Pair your PC in Gateway settings and enable its owner profile.")
    LinkPanel {
        Text("Set up on your PC", fontWeight = FontWeight.Bold)
        LinkNote("1   Enable Nexus Link in Windows Gateway.")
        LinkNote("2   Open the UE 5.9 project with Nexus Link and Unreal MCP enabled. Keep MCP on localhost.")
        LinkNote("3   Open a level outside Play mode. For placement, select one surface or static mesh actor.")
    }
    LinkNote("Checking an editor reads its project, level and selection. No model leaves this device until you review and send.")
    TextButton(onClick = state::open, enabled = !state.busy) { Text("Refresh connections") }
}

@Composable
internal fun LinkSummary(transfer: LinkTransfer) {
    val plan = transfer.plan
    LinkPanel {
        LinkPair("PC", transfer.gateway.label)
        LinkProject(transfer.editor)
        HorizontalDivider()
        LinkPair("Add", "${plan.name} · static mesh")
        LinkPair(plan.target.uppercase(), plan.geometry)
        LinkPair("Scale · collision", "${plan.heightCm} cm · ${if (plan.collision == "hulls") "Hull" else plan.collision}")
        LinkPair("Materials", plan.surface)
        val action = when (plan.placement) {
            "surface" -> "On selected surface"
            "origin" -> "At world origin"
            "replace" -> "Replace selected mesh"
            else -> "Import only"
        }
        LinkPair("Placement", action + if (plan.placement == "none") "" else " · ${plan.yaw}°")
        LinkPair("Camera", if (plan.shot == "none") "Off" else "${plan.shot} · 6 s · 24 fps")
        LinkPair("Compare", if (plan.capture) "Before + after" else "Off")
        LinkPair("Overwrite / save", "Off / Off")
    }
    LinkTitle("New folder")
    Text("/Game/Nexus/Imports/${transfer.id.replace("-", "")}", fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun LinkReview(state: NexusLinkPresenter, dismiss: () -> Unit) {
    val transfer = state.proposal ?: return
    LinkSummary(transfer)
    LinkNote("Send only this ${linkSize(transfer.bytes)} and the reviewed settings to ${transfer.gateway.label}. No chat, prompt or reference photos are added. Review once in Unreal before import.")
    LinkNote("Gateway keeps the transfer for 24 hours. After approval the project retains a source copy for reimport.")
    if (transfer.plan.capture) LinkNote("The PC can return two viewport images. They may include other project content.")
    LinkMainAction("Send for PC approval", Icons.AutoMirrored.Rounded.Send, !state.busy, "mesh.link.send", state::send)
    TextButton(onClick = { state.back(dismiss) }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) { Text("Edit plan") }
}

@Composable
private fun linkPermission(dismiss: () -> Unit): Boolean {
    if (Build.VERSION.SDK_INT < 37) return true
    val context = LocalContext.current
    val permission = "android.permission.ACCESS_LOCAL_NETWORK"
    var granted by remember { mutableStateOf(context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    if (!granted) {
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text("Reach your paired PC") },
            text = { Text("Nexus Link needs local network access for Windows Gateway. Allow it here or in Android app settings.") },
            confirmButton = { TextButton(onClick = { request.launch(permission) }) { Text("Allow access") } },
            dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } }
        )
    }
    return granted
}

@Composable
internal fun NexusLinkDialog(session: MeshSession, row: MeshRecord) {
    val client = session.nexus ?: return
    val prefs = StudioPreferences.observe()
    if (session.privateMode || !prefs.linkEnabled || !prefs.meshEnabled || !session.canExport(row) || row.file != "model.glb") return
    val dismiss = { session.linkId = null }
    if (client.protection.collectAsState().value.enabled) {
        LaunchedEffect(row.id) { dismiss() }
        return
    }
    if (!linkPermission(dismiss)) return
    val scope = rememberCoroutineScope()
    val state = remember(row) { NexusLinkPresenter(row, client, scope) }
    LaunchedEffect(state) { state.open() }
    val receipt = state.job?.receipt
    val title = when {
        state.page != LinkPage.TRACK -> state.page.title
        receipt?.state == "pending" -> "Awaiting approval"
        receipt?.state == "importing" -> "Importing in Unreal"
        receipt?.complete == true -> "Unreal receipt"
        else -> "Transfer status"
    }
    Dialog(
        onDismissRequest = { state.back(dismiss) },
        properties = DialogProperties(usePlatformDefaultWidth = false, securePolicy = SecureFlagPolicy.SecureOn)
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background.copy(alpha = 1f)) {
            Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().testTag("mesh.link.dialog")) {
                    Row(Modifier.fillMaxWidth().padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { state.back(dismiss) }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                        Text(title, Modifier.weight(1f), fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
                        if (state.page == LinkPage.TRACK) {
                            IconButton(onClick = { state.refresh() }, enabled = !state.busy) { Icon(Icons.Rounded.Refresh, "Refresh receipt") }
                        } else {
                            IconButton(onClick = state::newPlan, enabled = !state.busy && state.page != LinkPage.CONNECT) {
                                Icon(Icons.Rounded.Computer, "Change workstation")
                            }
                        }
                    }
                    if (state.busy && !state.progress) LinearProgressIndicator(Modifier.fillMaxWidth())
                    state.error?.let { Box(Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) { LinkNote(it, warning = true) } }
                    androidx.compose.runtime.key(state.page) {
                        Column(
                            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(15.dp)
                        ) {
                            LinkAsset(session, row, state)
                            when (state.page) {
                                LinkPage.CONNECT -> LinkConnections(state)
                                LinkPage.PLAN -> LinkControls(state)
                                LinkPage.REVIEW -> LinkReview(state, dismiss)
                                LinkPage.TRACK -> LinkResult(state, dismiss) { session.show(id = it) }
                            }
                        }
                    }
                }
            }
        }
    }
}
