package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Collections
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Title
import androidx.compose.material.icons.rounded.ViewInAr
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.common.appBaseBackground
import dev.chungjungsoo.gptmobile.presentation.ui.studio.DamagedStudioItem
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioPreview
import dev.chungjungsoo.gptmobile.studio.StudioImage
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.mesh.MESH_GEO
import dev.chungjungsoo.gptmobile.studio.mesh.MeshEngine
import dev.chungjungsoo.gptmobile.studio.mesh.MeshRecord
import dev.chungjungsoo.gptmobile.studio.mesh.TRIPO_CREDITS
import dev.chungjungsoo.gptmobile.studio.mesh.canCheckPhoto
import dev.chungjungsoo.gptmobile.studio.mesh.lastPhotoUpdate
import dev.chungjungsoo.gptmobile.studio.mesh.meshOps
import dev.chungjungsoo.gptmobile.studio.mesh.meshViews
import dev.chungjungsoo.gptmobile.studio.mesh.reconnectingPhoto
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class MeshShelf(val label: String) {
    ALL("All"),
    MODELS("Models"),
    RENDERS("Renders"),
    EXPORTS("Exports"),
    JOBS("Jobs");

    fun includes(row: MeshRecord): Boolean = when (this) {
        ALL -> true
        MODELS -> row.extension == "glb"
        RENDERS -> row.file.isNotBlank() && row.operation in setOf("render", "turntable")
        EXPORTS -> row.file.isNotBlank() && !MODELS.includes(row) && !RENDERS.includes(row)
        JOBS -> row.active || row.canResume || row.phase == "failed"
    }
}

internal val LocalMakeMesh = staticCompositionLocalOf<((String) -> Unit)?> { null }

@Composable
internal fun MeshCard(row: MeshRecord, session: MeshSession, inChat: Boolean = false) {
    if (inChat && row.engine?.tripo == true && !session.privateMode) {
        TripoChatCard(row, session)
        return
    }
    if (inChat && !session.privateMode && row.roomId > 0 && row.inlineGeneration) {
        GatewayModelCard(row, session)
        return
    }
    Surface(
        onClick = { session.show(id = row.id) },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp).testTag("mesh.asset"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer
    ) {
        val tint = if (row.phase == "failed") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            val badge = when {
                MeshShelf.RENDERS.includes(row) -> Icons.Rounded.PhotoCamera
                MeshShelf.EXPORTS.includes(row) -> Icons.Rounded.Layers
                else -> Icons.Rounded.ViewInAr
            }
            Box(
                Modifier.size(52.dp).background(
                    Brush.linearGradient(listOf(tint.copy(alpha = .24f), tint.copy(alpha = .05f))),
                    RoundedCornerShape(16.dp)
                ),
                contentAlignment = Alignment.Center
            ) { Icon(badge, null, tint = tint) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("3D Studio  ·  " + (row.engine?.displayLabel ?: "On device"), color = tint, style = MaterialTheme.typography.labelMedium)
                Text(row.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (row.active) {
                    val pct = row.percent.takeUnless { row.reconnectingPhoto }
                    if (pct == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else LinearProgressIndicator(progress = { pct / 100f }, modifier = Modifier.fillMaxWidth())
                }
                if (inChat) LinkEntry(session, row, inline = true)
                Text(listOfNotNull(if (row.reconnectingPhoto) "Reconnecting to Gateway" else row.status, row.percent?.takeIf { row.active && !row.reconnectingPhoto }?.let { "$it%" }, row.extension.uppercase().ifEmpty { null }, row.collection.ifBlank { null }, if (row.favourite) "★" else null).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun PhotoReconnect(row: MeshRecord, enabled: Boolean, checkNow: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().testTag("mesh.gateway.reconnect"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    if (row.checkingPhoto) "Checking Gateway…" else "Reconnecting to Gateway…",
                    modifier = Modifier.testTag("mesh.gateway.status").semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.onSurface
                )
                row.lastPhotoUpdate?.let {
                    Text("Last update · $it", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
            }
            OutlinedButton(
                onClick = checkNow,
                enabled = enabled && row.canCheckPhoto,
                modifier = Modifier.testTag("mesh.gateway.check")
            ) { Text("Check now") }
        }
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(
            if (row.photoFailures >= 3) {
                "Check that Gateway is open and your phone can reach the PC. We’ll keep trying."
            } else {
                "Your PC may still be working. We’ll check again automatically."
            },
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant
        )
    }
}

/** A repeated tap on the selected choice keeps the camera and the active renderer. */
@Composable
internal fun PhotoModelTabs(model: Boolean, enabled: Boolean, select: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier.clip(RoundedCornerShape(24.dp)).background(colors.surfaceContainerHigh).selectableGroup(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        for (showModel in listOf(false, true)) {
            val selected = model == showModel
            Row(
                Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp))
                    .background(if (selected) colors.primaryContainer else colors.surfaceContainerHigh)
                    .testTag(if (showModel) "mesh.gateway.model" else "mesh.gateway.photo")
                    .selectable(selected, enabled = enabled, role = Role.RadioButton) {
                        if (!selected) select(showModel)
                    },
                horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val tint = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant
                if (LocalDensity.current.fontScale <= 1.2f) {
                    Icon(if (showModel) Icons.Rounded.ViewInAr else Icons.Rounded.Image, null, Modifier.size(18.dp), tint = tint)
                }
                Text(if (showModel) "3D" else "Photo", style = MaterialTheme.typography.labelLarge, color = tint)
            }
        }
    }
}

@Composable
internal fun GatewayModelCard(
    row: MeshRecord,
    session: MeshSession,
    original: (@Composable () -> Unit)? = null,
    poster: (@Composable () -> Unit)? = null
) {
    if (session.privateMode || row.roomId <= 0 || !row.inlineGeneration || row.engine?.cloud != false) return
    val ready = row.phase == "done" && row.file == "model.glb"
    val expanded = ready && session.inlineModel == row.id && !session.visible
    val paired = ready && original != null
    var actions by remember(row.id, expanded) { mutableStateOf(false) }
    val enabled = !session.visible && !session.busy
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = if (original == null) 12.dp else 0.dp, vertical = 6.dp).testTag("mesh.gateway.chat"),
        shape = RoundedCornerShape(22.dp),
        color = colors.surfaceContainer
    ) {
        Column(Modifier.padding(if (paired) 6.dp else 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (paired) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    PhotoModelTabs(
                        expanded,
                        enabled,
                        { session.selectInChat(row, it) },
                        Modifier.weight(1f).testTag("mesh.gateway.preview")
                    )
                    IconButton(
                        onClick = { session.show(id = row.id) },
                        enabled = enabled,
                        modifier = Modifier.testTag("mesh.gateway.open")
                    ) { Icon(Icons.AutoMirrored.Rounded.OpenInNew, "Open 3D Studio", tint = colors.primary) }
                    IconButton(
                        onClick = { actions = !actions },
                        enabled = enabled && expanded,
                        modifier = Modifier.testTag("mesh.gateway.actions")
                    ) { Icon(Icons.Rounded.MoreVert, if (actions) "Hide model actions" else "Show model actions") }
                }
                if (actions && expanded) {
                    if (session.canExport(row)) session.store?.artifact(row)?.let { MeshExport(it, session, row) }
                    LinkEntry(session, row, inline = true)
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Rounded.ViewInAr,
                        null,
                        Modifier.background(colors.primary.copy(alpha = .12f), RoundedCornerShape(20.dp)).padding(9.dp).size(22.dp),
                        tint = colors.primary
                    )
                    Column(Modifier.weight(1f)) {
                        val title = when {
                            row.reconnectingPhoto -> "3D Studio"
                            row.phase == "downloading" -> "Saving model"
                            row.active -> "Creating 3D model"
                            else -> "3D Studio"
                        }
                        Text(title, style = MaterialTheme.typography.titleMedium)
                        if (!row.imageShortcut) {
                            Text(row.title, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (row.active) {
                        TextButton(
                            onClick = { session.stop(row) },
                            enabled = enabled && !row.pauseAfterSubmit,
                            modifier = Modifier.testTag("mesh.gateway.cancel")
                        ) { Text(if (row.phase == "downloading" && row.imageShortcut) "Pause" else "Cancel") }
                    } else if (session.canResume(row)) {
                        OutlinedButton(onClick = { session.resume(row) }, enabled = enabled, modifier = Modifier.testTag("mesh.gateway.resume")) {
                            Text(if (row.phase == "unsent") "Retry" else "Resume")
                        }
                    }
                }
            }
            if (row.reconnectingPhoto) {
                PhotoReconnect(row, enabled) { session.checkPhoto(row) }
            } else if (!ready) {
                val progress = row.percent?.takeIf { row.phase == "running" && it in 1..99 }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        row.status,
                        modifier = Modifier.weight(1f).testTag("mesh.gateway.status").semantics { liveRegion = LiveRegionMode.Polite },
                        color = if (row.phase == "failed") colors.error else colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (progress != null) Text("$progress%", style = MaterialTheme.typography.labelLarge, color = colors.primary)
                }
                if (row.active) {
                    if (progress == null) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
            if (!expanded) original?.invoke()
            session.errorFor(row)?.let { Text(it, color = colors.error) }
            // Keep only this card warm during a quick comparison. Changing cards, leaving chat or
            // opening Studio drops the cache immediately. Photo always disposes the GL surface.
            if (ready) {
                val controls = rememberSaveableStateHolder()
                val cache = if (paired && !session.visible && (expanded || session.inlineModel == null)) {
                    remember(row.id) { MeshPreviewCache() }
                } else {
                    null
                }
                if (!expanded && cache?.populated == true) {
                    LaunchedEffect(cache) {
                        kotlinx.coroutines.delay(15_000)
                        cache.clear()
                    }
                }
                if (expanded) {
                    session.store?.artifact(row)?.let { file ->
                        controls.SaveableStateProvider(row.id) {
                            MeshViewer(
                                file,
                                Modifier.fillMaxWidth().testTag("mesh.gateway.viewer"),
                                compact = true,
                                inlineTools = original != null,
                                cache = cache,
                                poster = poster
                            )
                        }
                    }
                }
            }
            if (!paired) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (ready && original == null) {
                        OutlinedButton(
                            onClick = { session.previewInChat(row) },
                            enabled = enabled,
                            modifier = Modifier.testTag("mesh.gateway.preview")
                        ) { Text(if (expanded) "Collapse" else "View in 3D") }
                    }
                    TextButton(onClick = { session.show(id = row.id) }, enabled = enabled) { Text("Open 3D Studio") }
                }
                if (ready) LinkEntry(session, row, inline = true)
                if (expanded && session.canExport(row)) session.store?.artifact(row)?.let { MeshExport(it, session, row) }
            }
        }
    }
}

@Composable
internal fun MeshStudio(
    session: MeshSession,
    owner: (suspend () -> ChatRoomV2)? = null,
    onText: (() -> Unit)? = null,
    onConcept: ((String) -> Unit)? = null,
    studioImages: List<StudioImage> = emptyList(),
    gatewayReferences: (suspend () -> List<StudioModel>)? = null,
    onGatewayReference: ((String, StudioModel) -> Unit)? = null,
    accepted: (MeshRecord, MeshDraft) -> Unit = { _, _ -> }
) {
    val gallery = remember(session, session.privateMode) { MeshGalleryState() }
    if (!session.visible) return
    val records by session.records.collectAsStateWithLifecycle()
    val selected = records.firstOrNull { it.id == session.detail }
    TrackOpenedModel(gallery, selected)
    val draft = session.draft
    val privateMode = session.privateMode
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && session.visible && session.generationEnabled && session.privateMode == privateMode && !session.busy) {
            session.importFile(uri, owner, accepted)
        }
    }
    val importGlb = { importer.launch(arrayOf("*/*")) }
    val library = draft == null && selected == null
    fun back() {
        when {
            session.busy -> session.dismiss()
            library && gallery.searching -> gallery.toggleSearch()
            draft?.operation == "generate" && session.page != MeshPage.SOURCE ->
                session.page = if (draft.mode == MeshSource.MULTI && session.page == MeshPage.REVIEW) MeshPage.SETTINGS else MeshPage.SOURCE
            selected != null -> session.show()
            else -> session.dismiss()
        }
    }
    // App scenes may deliberately use transparent surfaces. A full-screen studio must own its backdrop.
    val background = appBaseBackground().copy(alpha = 1f)
    val scheme = MaterialTheme.colorScheme
    Dialog(
        onDismissRequest = ::back,
        properties = DialogProperties(usePlatformDefaultWidth = false, securePolicy = if (privateMode || session.tripoSelected || selected?.engine?.tripo == true) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit)
    ) {
        MaterialTheme(colorScheme = scheme.copy(background = background, surface = scheme.surface.copy(alpha = 1f))) {
            Surface(Modifier.fillMaxSize(), color = background, contentColor = scheme.onSurface) {
                Column(Modifier.safeDrawingPadding().imePadding().testTag("mesh.studio")) {
                    MeshHeader(session, importGlb, gallery::toggleSearch)
                    if (session.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (privateMode || session.error != null) {
                        Column(Modifier.fillMaxWidth().heightIn(max = 108.dp).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                            session.error?.let { MeshNote(it, warning = true) }
                            if (privateMode) MeshNote("Private session · On-device viewing only. Sharing and external processing are off.")
                        }
                    }
                    key(selected?.id, draft?.operation) {
                        when {
                            selected != null -> Column(
                                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) { MeshDetail(session, selected) }
                            draft != null && session.generationEnabled && !privateMode ->
                                MeshForm(session, draft, owner, onText, onConcept, studioImages, gatewayReferences, onGatewayReference, accepted)
                            else -> MeshGallery(session, records, importGlb, { session.openSample(owner, accepted) }, Modifier.weight(1f).fillMaxWidth(), gallery)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun <T> Choices(label: String, items: List<T>, current: T?, select: (T) -> Unit, enabled: Boolean, text: (T) -> String) {
    Text(label, style = MaterialTheme.typography.labelLarge)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { item -> FilterChip(item == current, { select(item) }, { Text(text(item)) }, enabled = enabled) }
    }
}

@Composable
private fun ColumnScope.MeshForm(
    session: MeshSession,
    form: MeshDraft,
    owner: (suspend () -> ChatRoomV2)?,
    onText: (() -> Unit)?,
    onConcept: ((String) -> Unit)?,
    studioImages: List<StudioImage>,
    gatewayReferences: (suspend () -> List<StudioModel>)?,
    onGatewayReference: ((String, StudioModel) -> Unit)?,
    accepted: (MeshRecord, MeshDraft) -> Unit
) {
    val context = LocalContext.current
    val generate = form.operation == "generate"
    val engine = session.engine?.takeIf { it.tripo == session.tripoSelected && (generate || !it.cloud) }
    val editable = !session.busy
    val permission = "android.permission.ACCESS_LOCAL_NETWORK"
    val grant = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (session.visible && !session.privateMode && !session.cloudEnabled && !session.tripoSelected && !session.busy && session.draft == form) {
            if (it) session.discover(false) else session.error = "Allow local network access to reach Gateway."
        }
    }
    fun checkGateway() {
        if (session.cloudEnabled || session.tripoSelected) session.clearRemote()
        if (Build.VERSION.SDK_INT >= 37 && context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            grant.launch(permission)
        } else {
            session.discover(false)
        }
    }
    LaunchedEffect(session, session.pendingGatewayCheck) {
        if (session.consumeGatewayCheck()) checkGateway()
    }
    val guided = generate && form.mode == MeshSource.MULTI
    val page = if (generate) session.page else MeshPage.REVIEW
    var editingTripo by remember(session, session.tripoSelected, engine?.tripo, page) { mutableStateOf(false) }
    var seedText by remember(form.operation, engine?.uid) { mutableStateOf(form.options.seed.toString()) }
    val validSettings = !editingTripo && (engine?.cloud != false || seedText.toIntOrNull() == form.options.seed)
    fun navigate(next: MeshPage) {
        if (!editable || next == page) return
        if (next == MeshPage.REVIEW && (!form.sourceReady || !validSettings)) return
        session.page = next
    }
    val reference = remember(session, session.privateMode, form.mode) { GatewayReferenceState() }
    key(page, form.mode) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val viewportHeight = (maxHeight - 340.dp).coerceIn(208.dp, 376.dp)
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (guided) {
                    Box(Modifier.padding(horizontal = 16.dp)) {
                        MeshSteps(page.ordinal, editable, form.sourceReady && validSettings) { navigate(MeshPage.entries[it]) }
                    }
                }
                if (page == MeshPage.SOURCE) {
                    MeshSourcePanel(session, form, engine, studioImages, viewportHeight)
                } else {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (generate) {
                            MeshSummary(session, form, page)
                        } else {
                            form.source?.let { source ->
                                TextButton({ session.show(id = source.id) }, enabled = editable) { Text("Back to model") }
                            }
                        }
                        if (!guided || page == MeshPage.SETTINGS) {
                            MeshPlan(form, engine, editable) { session.draft = form.copy(options = it) }
                        }
                        MeshProcessing(session, form, engine, ::checkGateway, editingTripo, { editingTripo = it }, seedText, { seedText = it }) {
                            if (form == session.draft && engine == session.engine && validSettings && !session.busy) session.submit(owner, accepted)
                        }
                    }
                }
                if (generate && form.mode == MeshSource.TEXT && !session.privateMode && gatewayReferences != null && onGatewayReference != null) {
                    GatewayReferencePicker(reference, gatewayReferences, editable, form.sourceReady) { model ->
                        if (session.prepareReference(form)) onGatewayReference(form.text, model)
                    }
                }
                if (generate && form.mode == MeshSource.TEXT && onConcept != null && form.text.isNotBlank() && reference.selectedKey == null) {
                    TextButton(onClick = {
                        if (session.prepareReference(form)) onConcept(form.text)
                    }, enabled = editable && form.sourceReady, modifier = Modifier.padding(horizontal = 12.dp)) {
                        Text("Create a reference in Image Studio")
                    }
                }
                if (form.composer && onText != null) {
                    TextButton(onClick = {
                        session.dismiss()
                        onText()
                    }, enabled = editable, modifier = Modifier.padding(horizontal = 12.dp)) { Text("Send original as text") }
                }
            }
        }
    }
    if (page != MeshPage.REVIEW) {
        val next = when {
            page == MeshPage.SETTINGS && !form.sourceReady -> MeshPage.SOURCE
            guided && page == MeshPage.SOURCE -> MeshPage.SETTINGS
            else -> MeshPage.REVIEW
        }
        val label = when (next) {
            MeshPage.SOURCE -> "Back to source"
            MeshPage.SETTINGS -> "Continue to settings"
            MeshPage.REVIEW -> "Review generation"
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Button(
            { navigate(next) },
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp).fillMaxWidth().heightIn(min = 52.dp)
                .testTag(if (next == MeshPage.REVIEW) "mesh.review" else "mesh.next"),
            enabled = editable && (next != MeshPage.REVIEW || form.sourceReady && validSettings),
            shape = RoundedCornerShape(16.dp)
        ) {
            if (next == MeshPage.REVIEW) Icon(Icons.Rounded.AutoAwesome, null, Modifier.padding(end = 8.dp).size(20.dp))
            Text(label, fontWeight = FontWeight.Bold)
            if (next == MeshPage.SETTINGS) Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.padding(start = 8.dp).size(20.dp))
        }
    }
}

@Composable
private fun MeshSourcePanel(session: MeshSession, form: MeshDraft, engine: MeshEngine?, studioImages: List<StudioImage>, viewportHeight: Dp) {
    val colors = MaterialTheme.colorScheme
    val guided = form.mode == MeshSource.MULTI
    val editable = !session.busy
    var changeMode by remember { mutableStateOf(false) }
    val roomy = LocalDensity.current.fontScale <= 1.1f
    if (!guided) MeshCreateViewport(Modifier.heightIn(max = viewportHeight))
    Column(
        Modifier.fillMaxWidth().background(colors.surfaceContainerLow, RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (!guided || changeMode) {
            val shape = RoundedCornerShape(15.dp)
            Row(Modifier.fillMaxWidth().background(colors.surfaceContainerHigh, shape).padding(3.dp).selectableGroup()) {
                MeshSource.entries.forEach { mode ->
                    val active = mode == form.mode
                    Row(
                        Modifier.weight(1f).clip(shape).background(if (active) colors.primary.copy(alpha = .13f) else colors.surfaceContainerHigh)
                            .testTag("mesh.mode." + mode.name)
                            .selectable(active, editable, Role.Tab) {
                                session.draft = form.switchSource(mode)
                                changeMode = false
                            }.heightIn(min = 46.dp).padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val tint = if (active) colors.primary else colors.onSurfaceVariant
                        if (roomy) {
                            val glyph = when (mode) {
                                MeshSource.TEXT -> Icons.Rounded.Title
                                MeshSource.IMAGE -> Icons.Rounded.Image
                                MeshSource.MULTI -> Icons.Rounded.Collections
                            }
                            Icon(glyph, null, Modifier.size(16.dp), tint = tint)
                        }
                        Text(
                            mode.label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = tint
                        )
                    }
                }
            }
        }
        if (form.mode == MeshSource.TEXT) {
            val limit = engine?.promptLimit ?: MESH_PROMPT_LIMIT
            val ideas = remember {
                listOf(
                    "Orange robot with a black glass visor and glowing mint eyes.",
                    "Teal handheld arcade console with a tiny mountain landscape on the screen.",
                    "Foldable violet headphones with padded ear cups and a satin finish.",
                    "Compact amber film camera with a knurled metal lens."
                )
            }
            OutlinedTextField(
                form.text, { session.draft = form.copy(text = it) }, Modifier.fillMaxWidth().testTag("mesh.prompt"),
                placeholder = { Text("Describe one object…") }, enabled = editable, shape = RoundedCornerShape(16.dp),
                trailingIcon = {
                    IconButton({
                        val next = (ideas.indexOf(form.text) + 1) % ideas.size
                        session.draft = form.copy(text = ideas[next])
                    }, enabled = editable, modifier = Modifier.testTag("mesh.idea")) {
                        Icon(Icons.Rounded.Shuffle, "Try a sample prompt", tint = colors.primary)
                    }
                },
                isError = form.text.length > MESH_PROMPT_LIMIT || form.text.trim().length > limit, minLines = 2, maxLines = 5
            )
            if (form.text.length > MESH_PROMPT_LIMIT || form.text.trim().length > limit) {
                Text("Shorten the description to $limit characters (${form.text.length} entered).", color = colors.error)
            }
        } else {
            MeshGuidedSource(session, form, studioImages, single = !guided) { changeMode = !changeMode }
            if (form.photos.isNotEmpty()) {
                OutlinedTextField(
                    form.displayName,
                    { session.draft = form.copy(photoName = it.take(180)) },
                    Modifier.fillMaxWidth().testTag("mesh.photo.name"),
                    label = { Text("Model name · saved locally") },
                    enabled = editable,
                    shape = RoundedCornerShape(16.dp),
                    maxLines = 2
                )
            }
        }
        if (!guided) {
            MeshPlan(form, engine, editable, { session.page = MeshPage.SETTINGS }) { session.draft = form.copy(options = it) }
            MeshProviderRow(session) { session.page = MeshPage.SETTINGS }
        }
    }
}

@Composable
private fun MeshSummary(session: MeshSession, form: MeshDraft, page: MeshPage) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (page == MeshPage.SETTINGS) "Settings" else "Review generation", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        TextButton({ session.page = MeshPage.SOURCE }, enabled = !session.busy, modifier = Modifier.testTag("mesh.edit.source")) { Text("Edit source") }
    }
    if (form.photos.isEmpty()) {
        if (form.mode == MeshSource.TEXT && form.text.isNotBlank()) Text(form.text)
    } else {
        if (form.displayName.isNotBlank()) Text(form.displayName, style = MaterialTheme.typography.titleSmall)
        val views = if (session.tripoSelected) form.viewOrder else meshViews
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            form.photos.forEachIndexed { index, photo ->
                Column {
                    StudioPreview(photo.uri?.toString() ?: photo.path, views[index], Modifier.size(68.dp).clip(RoundedCornerShape(12.dp)), edge = 192)
                    Text(views[index], style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

@Composable
private fun <T : Any> GatewayPicker(
    title: String,
    tag: String,
    offers: List<T>,
    selected: T?,
    enabled: Boolean,
    label: (T) -> String,
    detail: (T) -> String,
    choose: (T) -> Unit
) {
    var expanded by remember(offers) { mutableStateOf(false) }
    Text(title, style = MaterialTheme.typography.titleSmall)
    OutlinedButton(
        onClick = { expanded = true },
        enabled = enabled && offers.isNotEmpty(),
        modifier = Modifier.fillMaxWidth().testTag(tag)
    ) {
        Text(selected?.let(label) ?: "Choose a model", Modifier.weight(1f))
        Icon(Icons.Rounded.ExpandMore, null)
    }
    if (!expanded || !enabled) return
    var query by remember { mutableStateOf("") }
    val filtered = offers.filter { label(it).contains(query.trim(), true) || detail(it).contains(query.trim(), true) }
    AlertDialog(
        onDismissRequest = { expanded = false },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Search models") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (filtered.isEmpty()) Text("No matching models")
                LazyColumn(Modifier.heightIn(max = 360.dp).selectableGroup()) {
                    items(filtered) { offer ->
                        Column(
                            Modifier.fillMaxWidth().selectable(
                                selected = offer == selected,
                                role = Role.RadioButton,
                                onClick = {
                                    expanded = false
                                    choose(offer)
                                }
                            ).padding(vertical = 12.dp)
                        ) {
                            Text(label(offer), fontWeight = FontWeight.SemiBold)
                            val status = if (offer == selected) "Selected · ${detail(offer)}" else detail(offer)
                            Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { expanded = false }) { Text("Close") } }
    )
}

private class GatewayReferenceState {
    var models by mutableStateOf(emptyList<StudioModel>())
    var selectedKey by mutableStateOf<String?>(null)
}

@Composable
private fun GatewayReferencePicker(
    state: GatewayReferenceState,
    load: suspend () -> List<StudioModel>,
    enabled: Boolean,
    sourceReady: Boolean,
    review: (StudioModel) -> Unit
) {
    val context = LocalContext.current
    val permission = "android.permission.ACCESS_LOCAL_NETWORK"
    var refresh by remember { mutableStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val models = state.models
    val selected = models.singleOrNull { it.key == state.selectedKey }
    val grant = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) refresh++ else message = "Allow local network access to reach Gateway."
    }
    LaunchedEffect(refresh) {
        if (refresh == 0) return@LaunchedEffect
        loading = true
        message = null
        state.models = emptyList()
        try {
            val found = load()
            state.models = found
            if (found.isEmpty()) {
                message = "No compatible text-to-image models found. Check the Gateway image renderer and its models folder."
            } else if (state.selectedKey != null && found.none { it.key == state.selectedKey }) {
                message = "The selected image model is unavailable. Choose another model."
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            message = "Could not check image models. Check the Gateway connection and refresh."
        } finally {
            loading = false
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(
            onClick = {
                if (Build.VERSION.SDK_INT >= 37 && context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
                    grant.launch(permission)
                } else {
                    refresh++
                }
            },
            enabled = enabled && !loading,
            modifier = Modifier.testTag("mesh.gateway.images.refresh")
        ) {
            Text(if (refresh == 0 && models.isEmpty()) "Choose a Gateway image model" else "Refresh Gateway image models")
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (models.isNotEmpty()) {
            GatewayPicker(
                title = "Reference image model",
                tag = "mesh.gateway.image",
                offers = models,
                selected = selected,
                enabled = enabled,
                label = { it.label },
                detail = { it.id },
                choose = {
                    state.selectedKey = it.key
                    message = null
                }
            )
            if (selected != null) {
                Button(onClick = { review(selected) }, enabled = enabled && sourceReady, modifier = Modifier.fillMaxWidth()) {
                    Text("Review reference in Image Studio")
                }
            }
        }
        if (state.selectedKey != null) {
            TextButton(onClick = { state.selectedKey = null }, enabled = enabled && !loading) {
                Text("Use Image Studio default")
            }
        }
    }
}

@Composable
private fun MeshRouterPicker(session: MeshSession, form: MeshDraft, engine: MeshEngine?) {
    val offers = session.engines
    val enabled = !session.busy
    var expanded by remember(offers) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("3D model", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        TextButton({ session.discover(true) }, enabled = enabled, modifier = Modifier.testTag("mesh.models.refresh")) {
            Text("Refresh models")
        }
    }
    if (offers.size > 1 || engine == null) {
        Box(Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { expanded = true },
                enabled = enabled,
                modifier = Modifier.fillMaxWidth().testTag("mesh.models"),
                shape = RoundedCornerShape(16.dp)
            ) {
                Text(engine?.displayLabel ?: "Choose profile and model", Modifier.weight(1f))
                Icon(Icons.Rounded.ExpandMore, null)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                offers.forEachIndexed { index, offer ->
                    val price = offer.price(form.photos.size)
                    val detail = when {
                        price.isBlank() -> "Unavailable for this input"
                        form.photos.size > 1 && !offer.multi -> "Single image only"
                        else -> "Base USD $price"
                    }
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(offer.displayLabel, fontWeight = FontWeight.SemiBold)
                                Text(offer.modelId, style = MaterialTheme.typography.bodySmall)
                                Text(detail, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                            }
                        },
                        modifier = Modifier.testTag("mesh.model.$index"),
                        onClick = {
                            expanded = false
                            session.chooseEngine(offer)
                        }
                    )
                }
            }
        }
    }
    if (engine == null) return
    val inputs = buildList {
        if (engine.textPrice.isNotBlank()) add("Text")
        if (engine.imagePrice.isNotBlank()) add("Image")
        if (engine.multi) add("Multi-view")
        if (engine.pbr) add("PBR")
    }
    Text(engine.modelId, style = MaterialTheme.typography.bodySmall)
    Text(inputs.joinToString(" · "), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    when {
        engine.price(form.photos.size).isBlank() -> MeshNote("Choose a model with a price for this input or edit the source.", warning = true)
        form.photos.isEmpty() && form.text.trim().length > engine.promptLimit ->
            MeshNote("Edit the source to fit this model’s ${engine.promptLimit}-character limit.", warning = true)
        session.page == MeshPage.SETTINGS -> Text("Base USD ${engine.price(form.photos.size)} · Options and extra views may cost more.")
    }
}

@Composable
private fun MeshProcessing(
    session: MeshSession,
    form: MeshDraft,
    engine: MeshEngine?,
    checkGateway: () -> Unit,
    editingTripo: Boolean,
    onEditing: (Boolean) -> Unit,
    seedText: String,
    onSeed: (String) -> Unit,
    submit: () -> Unit
) {
    val generate = form.operation == "generate"
    val editable = !session.busy
    val settings = form.options
    if (generate && form.mode == MeshSource.MULTI && engine != null && (!engine.multi || !engine.cloud)) {
        MeshNote("This provider accepts a single image. Use only the front view or choose a multi-view provider.")
        TextButton({
            session.draft = form.switchSource(MeshSource.IMAGE)
            session.page = MeshPage.SOURCE
        }, enabled = editable, modifier = Modifier.testTag("mesh.front.only")) { Text("Use front image only") }
    }
    if (generate && form.mode == MeshSource.MULTI && session.page == MeshPage.REVIEW && engine != null && form.canSubmit(engine)) {
        MeshLabel("Output", "GLB")
        Text(engine.displayLabel, style = MaterialTheme.typography.titleMedium)
        if (!engine.tripo) Text(engine.modelId, style = MaterialTheme.typography.bodySmall)
        Text(
            settings.outputSummary(form.operation, engine.cloud, engine.supportsFaces) + if (!engine.pbr) {
                ""
            } else if (settings.pbr) {
                " · PBR on"
            } else {
                " · PBR off"
            }
        )
        TextButton({ session.page = MeshPage.SETTINGS }, enabled = editable) { Text("Edit settings") }
        MeshConfirm(form, engine, editable && engine.cloud == session.cloudEnabled, submit)
        return
    }
    MeshConnections(session, generate, checkGateway)
    if (generate && engine != null && !session.privateMode && !engine.cloud && !engine.tripo) {
        MeshDownloadsPanel(session, engine, checkGateway)
    }
    // Never charge the previous key while a replacement or removal is being reviewed.
    if (generate && !session.privateMode && session.tripoSelected) {
        MeshTripoProfile(
            configured = engine?.tripo == true,
            busy = session.busy,
            onSave = { session.editTripo(it) },
            onRemove = { session.editTripo(null) },
            onEditingChange = onEditing
        )
    }
    if (session.cloudEnabled && !session.tripoSelected && session.engines.isNotEmpty()) {
        MeshRouterPicker(session, form, engine)
    } else if (!session.cloudEnabled && session.engines.isNotEmpty()) {
        if (generate) {
            GatewayPicker(
                title = "Gateway 3D model",
                tag = "mesh.gateway.model",
                offers = session.engines,
                selected = engine,
                enabled = editable,
                label = { it.displayLabel },
                detail = { it.gatewayStatus },
                choose = session::chooseEngine
            )
        } else {
            val computers = session.engines.distinctBy { it.uid }.map { if (engine != null && it.uid == engine.uid) engine else it }
            if (computers.size > 1 || engine == null) {
                Choices("Gateway", computers, engine, session::chooseEngine, editable) { it.name }
            }
        }
    }
    if (engine == null) {
        if (session.cloudNotice == null && !session.tripoSelected) Text("Checking a connection never submits your asset.", style = MaterialTheme.typography.bodySmall)
    } else {
        MeshLabel("Output")
        val possible = form.operation in engine.operations
        val allowed = form.canSubmit(engine) &&
            (engine.cloud || !generate || seedText.toIntOrNull() == settings.seed)
        Text(
            engine.name + " · " + when {
                engine.tripo -> "H3.5 · Standard quality"
                engine.cloud -> engine.modelName
                generate -> engine.modelName.ifBlank { "TRELLIS.2" }
                else -> "Blender"
            },
            color = MaterialTheme.colorScheme.primary
        )
        if (!possible) {
            Text(if (generate) engine.setup.ifBlank { "Check ComfyUI and the TRELLIS.2 weights on this PC." } else "Install Blender on the selected PC and refresh.")
        }
        if (generate && !engine.cloud && "smoke" in engine.operations) {
            MeshGpuTest(session, engine, possible)
        }
        if (generate && engine.supportsFaces || form.operation in setOf("lod", "remesh")) {
            val targets = engine.faceChoices(settings.faces)
            if (targets.isEmpty()) Text("This model has no compatible face target. Choose another connection.")
            Choices(if (generate) "Target faces" else "Target triangles", targets, settings.faces, {
                session.draft = form.copy(options = settings.copy(faces = it))
            }, editable) { if (it % 1000 == 0) "${it / 1000}k" else it.toString() }
        }
        if (engine.cloud && engine.pbr) FilterChip(settings.pbr, { session.draft = form.copy(options = settings.copy(pbr = !settings.pbr)) }, { Text("PBR materials") }, enabled = editable)
        if (!engine.cloud && !(generate && engine.modelId == MESH_GEO) && form.operation in setOf("generate", "bake", "render", "turntable")) {
            Choices(if (generate || form.operation == "bake") "Texture size" else "Output size", if (form.operation == "turntable") listOf(512, 1024) else listOf(512, 1024, 2048), settings.texture, {
                session.draft = form.copy(options = settings.copy(texture = it))
            }, editable) { "$it px" }
        }
        if (!engine.cloud && generate) {
            OutlinedTextField(
                value = seedText,
                onValueChange = { value ->
                    if (value.length <= 10 && value.all { it in '0'..'9' }) {
                        onSeed(value)
                        value.toIntOrNull()?.let { session.draft = form.copy(options = settings.copy(seed = it)) }
                    }
                },
                enabled = editable,
                label = { Text("Seed") },
                singleLine = true,
                isError = seedText.toIntOrNull() == null
            )
            if (seedText.toIntOrNull() == null) Text("Enter a seed from 0 to 2147483647.")
        }
        if (form.operation in setOf("render", "turntable")) {
            Choices("Render device", listOf("auto", "gpu", "cpu"), settings.device, { session.draft = form.copy(options = settings.copy(device = it)) }, editable) { it.uppercase() }
            Choices("Samples", listOf(4, 16, 32), settings.samples, { session.draft = form.copy(options = settings.copy(samples = it)) }, editable) { it.toString() }
            if (form.operation == "turntable") Choices("Frames in PNG sequence", listOf(8, 16, 24, 48), settings.frames, { session.draft = form.copy(options = settings.copy(frames = it)) }, editable) { it.toString() }
        }
        if (generate && session.page == MeshPage.SETTINGS) return
        MeshConfirm(form, engine, editable && allowed && !editingTripo && engine.cloud == session.cloudEnabled) {
            if (!editingTripo) submit()
        }
    }
}

@Composable
private fun MeshConfirm(form: MeshDraft, engine: MeshEngine, enabled: Boolean, submit: () -> Unit) {
    val photos = form.photos
    val generate = form.operation == "generate"
    if (engine.cloud) {
        if (photos.size > 1 && !engine.multi) Text("This model accepts a single view. Remove the extra images to continue.")
        val price = engine.price(photos.size)
        if (engine.tripo) {
            val input = when (photos.size) {
                0 -> "Tripo receives only your prompt."
                1 -> "Tripo receives one photo. Your prompt and asset name stay on this device."
                else -> "Tripo receives ${photos.size} photos. Your prompt and asset name stay on this device."
            }
            val estimate = if (price.isBlank()) "No price available for this input." else "Estimated USD $price · $TRIPO_CREDITS credits."
            Text(
                "$estimate $input No zero data retention (ZDR). Stopping tracking does not cancel charges.",
                Modifier.testTag("mesh.tripo.terms"),
                style = MaterialTheme.typography.bodyMedium
            )
        } else {
            Text(if (price.isBlank()) "No price available for this input." else "Estimated base USD $price. Extra views and options may cost more. OpenRouter Global receives ${if (photos.isEmpty()) "your prompt" else "the selected images"}. No zero retention. Stopping locally does not cancel charges.")
        }
    } else {
        Text(if (generate && photos.size != 1) "Select one image for local generation. You can make a reference in Image Studio first." else "Local PC processing. The Gateway retains results for up to 24 hours. External ComfyUI may retain inputs.")
    }
    if (form.operation in setOf("stl", "3mf")) Text("Check dimensions, manifold edges and wall thickness before printing.")
    Button(
        onClick = submit,
        modifier = Modifier.fillMaxWidth().testTag("mesh.submit"),
        shape = RoundedCornerShape(16.dp),
        enabled = enabled
    ) {
        Text(
            when {
                engine.tripo -> "Send to Tripo · Paid"
                engine.cloud -> "Send to OpenRouter · Paid"
                else -> "Run on Gateway"
            }
        )
    }
}

@Composable
private fun MeshGpuTest(session: MeshSession, target: MeshEngine, ready: Boolean) {
    val records by session.records.collectAsStateWithLifecycle()
    val test = records.firstOrNull { it.tests(target) && (it.id == session.testId || it.active) }
    LaunchedEffect(test?.id, test?.phase, session.busy) {
        if (test != null && test.phase == "done") session.testComplete(test)
    }
    if (!ready) Text("The first test runs the selected model on a sample included with Gateway. It may take several minutes. Your photos stay on this phone during the test.")
    if (test != null) {
        MeshCard(test, session)
        if (test.active) TextButton(onClick = { session.stop(test) }, enabled = !session.busy) { Text("Cancel test") }
        if (session.canResume(test)) TextButton(onClick = { session.resume(test) }, enabled = !session.busy) { Text(if (test.phase == "unsent") stringResource(R.string.studio_retry_unsent) else "Resume tracking") }
    }
    if (test?.active != true && test?.canResume != true) {
        OutlinedButton(onClick = session::testGateway, enabled = !session.busy, modifier = Modifier.testTag("mesh.test")) {
            Text(if (ready) "Retest local GPU" else "Run local GPU test")
        }
    }
}

@Composable
private fun MeshDetail(session: MeshSession, row: MeshRecord) {
    val store = session.store ?: return
    if (row.phase == "damaged" && !session.privateMode) {
        DamagedStudioItem(row.id, { session.exportDamaged(row, it) }) { session.remove(row) }
        return
    }
    var name by remember { mutableStateOf(row.title) }
    var collection by remember { mutableStateOf(row.collection) }
    var confirm by remember { mutableStateOf(false) }
    Text(row.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis)
    if (row.reconnectingPhoto) {
        PhotoReconnect(row, !session.busy) { session.checkPhoto(row) }
    } else {
        Text(row.status + (row.percent?.takeIf { row.active }?.let { " · $it%" } ?: ""), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
    }
    if (row.active) {
        if (!row.reconnectingPhoto) LinearProgressIndicator(Modifier.fillMaxWidth())
        TextButton(onClick = { session.stop(row) }, enabled = !session.busy && !row.pauseAfterSubmit) {
            val label = when {
                row.pauseAfterSubmit -> "Stopping…"
                row.imageShortcut && row.phase == "downloading" -> "Pause download"
                row.engine?.tripo == true -> "Stop tracking"
                row.engine?.cloud == true -> "Stop waiting"
                else -> "Cancel"
            }
            Text(label)
        }
    }
    if (row.receipt.isNotBlank()) Text(row.receipt, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
    if (session.canResume(row)) {
        if (row.engine?.tripo == true && !session.tripoAvailable) {
            Text("Enable Tripo 3D in Plugins & Tools to resume tracking.")
        } else {
            Button(onClick = { session.resume(row) }, enabled = !session.busy) { Text(if (row.phase == "unsent") stringResource(R.string.studio_retry_unsent) else "Resume tracking") }
        }
    }
    if (row.file.isNotEmpty()) {
        val file = store.artifact(row)
        when (row.extension) {
            "glb" -> MeshViewer(file, Modifier.fillMaxWidth())
            "zip" -> if (row.operation == "turntable") MeshTurntable(file, row.options)
            "png" -> StudioPreview(file.path, row.title, Modifier.fillMaxWidth().height(240.dp), edge = 1024)
        }
        if (session.canExport(row)) MeshExport(file, session, row)
        if (row.extension == "glb" && session.generationEnabled && !session.privateMode) {
            LinkEntry(session, row)
            if (session.linkId == row.id) NexusLinkDialog(session, row)
            MeshLabel("Local Gateway tools")
            listOf(
                "Render" to listOf("render", "turntable"),
                "Geometry" to listOf("lod", "remesh", "bake"),
                "Export" to listOf("obj", "fbx", "blend", "stl", "3mf", "usdz")
            ).forEach { (title, operations) ->
                Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(18.dp)).padding(12.dp)) {
                    Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    operations.chunked(2).forEach { pair ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            pair.forEach { operation ->
                                OutlinedButton(
                                    onClick = { session.show(MeshDraft(source = row, operation = operation, options = session.composerOptions)) },
                                    enabled = !session.busy,
                                    shape = RoundedCornerShape(14.dp),
                                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                                    modifier = Modifier.weight(1f).testTag("mesh.tool.$operation")
                                ) { Text(meshOps.getValue(operation)) }
                            }
                        }
                    }
                }
            }
        }
        MeshLabel("File details")
        OutlinedTextField(name, { name = it.take(180) }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(collection, { collection = it.take(48) }, label = { Text("Collection") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Row {
            TextButton(onClick = { session.update(row, name, collection) }) { Text("Save details") }
            TextButton(onClick = { session.update(row, favourite = !row.favourite) }) { Text(if (row.favourite) "Unfavourite" else "Favourite") }
        }
        val related = session.records.collectAsStateWithLifecycle().value.filter { it.id == row.parent || it.parent == row.id }
        if (related.isNotEmpty()) {
            MeshLabel("Related versions")
            related.forEach { TextButton(onClick = { session.show(id = it.id) }) { Text(it.title, maxLines = 1) } }
        }
    }
    if (!row.active) {
        TextButton(onClick = { if (confirm) session.remove(row) else confirm = true }) {
            Text(if (confirm) "Confirm removal from this device" else "Remove from device")
        }
    }
}

@Composable
internal fun MeshExport(file: File, session: MeshSession, row: MeshRecord) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val mime = when (file.extension) {
        "glb" -> "model/gltf-binary"
        "png" -> "image/png"
        "zip" -> "application/zip"
        else -> "application/octet-stream"
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mime)) { uri ->
        if (uri != null && session.canExport(row)) session.export(row, uri)
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { save.launch("Nexus-${row.id.take(8)}.${file.extension}") }, enabled = !session.busy, modifier = Modifier.testTag("mesh.save")) { Text("Save ${file.extension.uppercase()}") }
        OutlinedButton(modifier = Modifier.testTag("mesh.share"), enabled = !session.busy, onClick = {
            scope.launch {
                if (!session.canExport(row)) return@launch
                try {
                    val uri = withContext(Dispatchers.IO) {
                        val dir = File(context.cacheDir, "chat-exports/mesh")
                        check(dir.isDirectory || dir.mkdirs())
                        dir.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - 86400000L }?.forEach { it.delete() }
                        val copy = File.createTempFile("Nexus-", ".${file.extension}", dir)
                        file.inputStream().use { input -> copy.outputStream().use { check(input.copyTo(it) == file.length()) } }
                        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", copy)
                    }
                    if (!session.canExport(row)) return@launch
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = mime
                        clipData = ClipData.newUri(context.contentResolver, "3D Studio", uri)
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(send, "Share asset"))
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    session.reportError(row, "Could not share this asset.")
                }
            }
        }) { Text("Share") }
    }
}
