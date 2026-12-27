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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.ViewInAr
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.ui.studio.DamagedStudioItem
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioPreview
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioUsage
import dev.chungjungsoo.gptmobile.presentation.ui.studio.TripoReferenceStrip
import dev.chungjungsoo.gptmobile.studio.StudioImage
import dev.chungjungsoo.gptmobile.studio.mesh.MeshInput
import dev.chungjungsoo.gptmobile.studio.mesh.MeshRecord
import dev.chungjungsoo.gptmobile.studio.mesh.TRIPO_CREDITS
import dev.chungjungsoo.gptmobile.studio.mesh.meshOps
import dev.chungjungsoo.gptmobile.studio.mesh.meshViews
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
                Text("3D Studio  ·  " + (row.engine?.name ?: "On device"), color = tint, style = MaterialTheme.typography.labelMedium)
                Text(row.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (row.active) {
                    val pct = row.percent
                    if (pct == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else LinearProgressIndicator(progress = { pct / 100f }, modifier = Modifier.fillMaxWidth())
                }
                Text(listOfNotNull(row.status, row.percent?.takeIf { row.active }?.let { "$it%" }, row.extension.uppercase().ifEmpty { null }, row.collection.ifBlank { null }, if (row.favourite) "★" else null).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
    accepted: (MeshRecord, MeshDraft) -> Unit = { _, _ -> }
) {
    if (!session.visible) return
    val records by session.records.collectAsStateWithLifecycle()
    val selected = records.firstOrNull { it.id == session.detail }
    val draft = session.draft
    val privateMode = session.privateMode
    // Keep filters and scroll position while inspecting a result. No queries go into saved state.
    var favourites by remember(session, privateMode) { mutableStateOf(false) }
    var query by remember(session, privateMode) { mutableStateOf("") }
    var shelf by remember(session, privateMode) { mutableStateOf(MeshShelf.ALL) }
    val scroll = rememberLazyListState()
    LaunchedEffect(query, shelf, favourites) { scroll.scrollToItem(0) }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) session.importFile(uri, owner, accepted)
    }
    Dialog(
        onDismissRequest = session::dismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, securePolicy = if (privateMode || session.tripoSelected) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit)
    ) {
        TripoTheme(session.tripoSelected || selected?.engine?.tripo == true) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Column(Modifier.safeDrawingPadding().imePadding().padding(horizontal = 16.dp).testTag("mesh.studio")) {
                    MeshHeader(session) { importer.launch(arrayOf("*/*")) }
                    if (session.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    key(selected?.id, draft != null) {
                        if (selected == null && draft == null) {
                            val visible = remember(records, query, favourites, shelf) {
                                records.filter {
                                    shelf.includes(it) &&
                                        (!favourites || it.favourite) &&
                                        (it.title + " " + it.collection + " " + it.extension).contains(query.trim(), true)
                                }
                            }
                            androidx.compose.foundation.lazy.LazyColumn(
                                Modifier.fillMaxSize(),
                                state = scroll,
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                item {
                                    session.error?.let { MeshNote(it, warning = true) }
                                    if (privateMode) MeshNote("Private session · On-device viewing only. Sharing and external processing are off.")
                                }
                                if (records.isEmpty()) {
                                    if (session.generationEnabled) item { MeshSampleCard(!session.busy) { session.openSample(owner, accepted) } }
                                    item { MeshLabel("Your library") }
                                    item { Text("Open the sample or import a self-contained GLB to inspect its materials, lighting and geometry.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                                } else {
                                    item {
                                        MeshLabel("Your library", visible.size.toString())
                                        if (!privateMode) StudioUsage(records.map { it.id + it.file }, mesh = true)
                                    }
                                    item {
                                        OutlinedTextField(
                                            query,
                                            { query = it },
                                            Modifier.fillMaxWidth(),
                                            label = { Text("Search models and collections") },
                                            shape = RoundedCornerShape(16.dp),
                                            singleLine = true
                                        )
                                    }
                                    item {
                                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            FilterChip(favourites, { favourites = !favourites }, { Text("Favourites") })
                                            if (!privateMode) {
                                                for (category in MeshShelf.entries) {
                                                    FilterChip(
                                                        shelf == category,
                                                        { shelf = category },
                                                        { Text(category.label + " · " + records.count(category::includes)) },
                                                        modifier = Modifier.testTag("mesh.shelf." + category.name)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    if (visible.isEmpty()) {
                                        item {
                                            Text("No matching assets.")
                                            TextButton(onClick = {
                                                shelf = MeshShelf.ALL
                                                query = ""
                                                favourites = false
                                            }) { Text("Clear filters") }
                                        }
                                    }
                                    items(visible.size, key = { visible[it].id }) { MeshCard(visible[it], session) }
                                    if (session.generationEnabled) item { TextButton({ session.openSample(owner, accepted) }, enabled = !session.busy) { Text("Open sample") } }
                                }
                            }
                        } else {
                            Column(
                                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 14.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                session.error?.let { MeshNote(it, warning = true) }
                                if (privateMode) MeshNote("Private session · On-device viewing only. Sharing and external processing are off.")
                                if (selected != null) MeshDetail(session, selected)
                                if (draft != null && session.generationEnabled && !privateMode) MeshForm(session, draft, owner, onText, onConcept, studioImages, accepted)
                            }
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
private fun MeshForm(
    session: MeshSession,
    form: MeshDraft,
    owner: (suspend () -> ChatRoomV2)?,
    onText: (() -> Unit)?,
    onConcept: ((String) -> Unit)?,
    studioImages: List<StudioImage>,
    accepted: (MeshRecord, MeshDraft) -> Unit
) {
    val context = LocalContext.current
    val photos = form.photos
    val promptTooLong = photos.isEmpty() && form.text.length > MESH_PROMPT_LIMIT
    val views = if (session.tripoSelected) form.viewOrder else meshViews
    val generate = form.operation == "generate"
    val engine = session.engine?.takeIf { it.tripo == session.tripoSelected && (generate || !it.cloud) }
    val settings = form.options
    val editable = !session.busy
    var seedText by remember(session.draft?.operation, session.engine?.uid) { mutableStateOf(settings.seed.toString()) }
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
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null && photos.size < 4 && !session.privateMode && session.draft == form && !session.busy) {
            val input = MeshInput(uri = uri)
            if (input !in photos || !session.tripoSelected) {
                session.draft = form.copy(photos = photos + input)
                session.error = null
            } else {
                session.error = "Choose a different image for each view."
            }
        }
    }
    if (session.tripoSelected) {
        TripoPlan(form, editable) { session.draft = form.copy(options = it) }
        TripoReferenceStrip(session, form, studioImages)
    } else {
        MeshPlan(form, engine, editable) { session.draft = form.copy(options = it) }
    }
    if (generate) {
        OutlinedTextField(
            if (photos.isEmpty()) form.text else form.displayName,
            { value ->
                session.draft = if (photos.isEmpty()) form.copy(text = value) else form.copy(photoName = value.take(180))
            },
            Modifier.fillMaxWidth().testTag(if (photos.isEmpty()) "mesh.prompt" else "mesh.photo.name"),
            label = { Text(if (photos.isEmpty()) "Describe one object" else "Asset name · stays on this device") },
            enabled = editable,
            shape = RoundedCornerShape(18.dp),
            isError = promptTooLong,
            minLines = if (photos.isEmpty()) 3 else 1,
            maxLines = if (photos.isEmpty()) 5 else 2
        )
        if (promptTooLong) {
            Text("Shorten the description to $MESH_PROMPT_LIMIT characters (${form.text.length} entered).", color = MaterialTheme.colorScheme.error)
        }
        photos.forEachIndexed { index, photo ->
            Row(
                Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(16.dp)).padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StudioPreview(photo.uri?.toString() ?: photo.path, views[index], Modifier.size(80.dp), edge = 256)
                Column(Modifier.weight(1f)) {
                    Text(views[index], color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
                    if (session.tripoSelected && index > 0) {
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            for (view in meshViews.drop(1)) {
                                FilterChip(
                                    selected = views[index] == view,
                                    onClick = { session.draft = form.assignView(index, view) },
                                    label = { Text(view) },
                                    enabled = editable,
                                    modifier = Modifier.testTag("tripo.angle.$index.$view")
                                )
                            }
                        }
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        if (index > 0) {
                            TextButton(
                                onClick = { session.draft = form.movePhoto(index, index - 1) },
                                enabled = editable,
                                modifier = Modifier.testTag("mesh.photo.move.$index")
                            ) { Text("Move to " + views[index - 1].lowercase()) }
                        }
                        TextButton(
                            onClick = { session.draft = form.removePhoto(index) },
                            enabled = editable,
                            modifier = Modifier.testTag("mesh.photo.remove.$index")
                        ) { Text("Remove") }
                    }
                }
            }
        }
        if (photos.size < 4) OutlinedButton(onClick = { picker.launch("image/*") }, enabled = editable) { Text("Add ${views[photos.size].lowercase()} image") }
        if (photos.isEmpty() && onConcept != null && form.text.isNotBlank()) {
            TextButton(onClick = {
                if (session.prepareReference(form)) onConcept(form.text)
            }, enabled = editable && !promptTooLong) { Text("Create a reference in Image Studio") }
        }
    } else {
        form.source?.let { source ->
            TextButton({ session.show(id = source.id) }, enabled = editable) { Text("Back to model") }
        }
    }
    MeshConnections(session, generate, ::checkGateway)
    // Never charge the previous key while a replacement or removal is being reviewed.
    var editingTripo by remember(session, session.tripoSelected, engine?.tripo) { mutableStateOf(false) }
    if (generate && !session.privateMode && session.tripoSelected) {
        MeshTripoProfile(
            configured = engine?.tripo == true,
            busy = session.busy,
            onSave = { session.editTripo(it) },
            onRemove = { session.editTripo(null) },
            onEditingChange = { editingTripo = it }
        )
    }
    if (session.engines.size > 1 || engine == null && session.engines.isNotEmpty()) Choices("Connection", session.engines, engine, session::chooseEngine, editable) { it.name }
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
                engine.cloud -> "HY 3D 3.6"
                generate -> "TRELLIS.2 INT8"
                else -> "Blender"
            },
            color = MaterialTheme.colorScheme.primary
        )
        if (!possible) {
            Text(if (generate) engine.setup.ifBlank { "Check ComfyUI and the TRELLIS.2 weights on this PC." } else "Install Blender on the selected PC and refresh.")
        }
        if (generate && !engine.cloud && "smoke" in engine.operations) {
            MeshGpuTest(session, engine.uid, possible)
        }
        if (generate || form.operation in setOf("lod", "remesh")) {
            val targets = engine.faceChoices(settings.faces)
            if (targets.isEmpty()) Text("This model has no compatible face target. Choose another connection.")
            Choices(if (generate) "Target faces" else "Target triangles", targets, settings.faces, {
                session.draft = form.copy(options = settings.copy(faces = it))
            }, editable) { if (it % 1000 == 0) "${it / 1000}k" else it.toString() }
        }
        if (engine.cloud && engine.pbr) FilterChip(settings.pbr, { session.draft = form.copy(options = settings.copy(pbr = !settings.pbr)) }, { Text("PBR materials") }, enabled = editable)
        if (!engine.cloud && form.operation in setOf("generate", "bake", "render", "turntable")) {
            Choices(if (generate || form.operation == "bake") "Texture size" else "Output size", if (form.operation == "turntable") listOf(512, 1024) else listOf(512, 1024, 2048), settings.texture, {
                session.draft = form.copy(options = settings.copy(texture = it))
            }, editable) { "$it px" }
        }
        if (!engine.cloud && generate) {
            OutlinedTextField(
                value = seedText,
                onValueChange = { value ->
                    if (value.length <= 10 && value.all { it in '0'..'9' }) {
                        seedText = value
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
        if (engine.cloud) {
            if (photos.size > 1 && !engine.multi) Text("This model accepts a single view. Remove the extra images to continue.")
            val price = engine.price(photos.size)
            if (engine.tripo) {
                val input = when (photos.size) {
                    0 -> "Tripo receives only your prompt."
                    1 -> "Tripo receives one photo. Your prompt and asset name stay on this device."
                    else -> "Tripo receives ${photos.size} photos. Your prompt and asset name stay on this device."
                }
                if (photos.size > 1) Text("Views · " + views.take(photos.size).joinToString(" / "), color = MaterialTheme.colorScheme.secondary)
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
            onClick = { if (!editingTripo) session.submit(owner, accepted) },
            modifier = Modifier.fillMaxWidth().testTag("mesh.submit"),
            shape = RoundedCornerShape(16.dp),
            enabled = editable && allowed && !editingTripo && engine.cloud == session.cloudEnabled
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
    if (form.composer && onText != null) {
        TextButton(onClick = {
            session.dismiss()
            onText()
        }, enabled = !session.busy) { Text("Send original as text") }
    }
}

@Composable
private fun MeshGpuTest(session: MeshSession, uid: String, ready: Boolean) {
    val records by session.records.collectAsStateWithLifecycle()
    val test = records.firstOrNull { it.engine?.uid == uid && it.operation == "smoke" && (it.id == session.testId || it.active) }
    LaunchedEffect(test?.id, test?.phase, session.busy) {
        if (test != null && test.phase == "done") session.testComplete(test.id, uid)
    }
    if (!ready) Text("The first test runs TRELLIS.2 on a sample included with Gateway. It may take several minutes. Your photos stay on this phone during the test.")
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
    Text(row.status + (row.percent?.takeIf { row.active }?.let { " · $it%" } ?: ""), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
    if (row.active) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        TextButton(onClick = { session.stop(row) }, enabled = !session.busy && !row.pauseAfterSubmit) {
            val label = when {
                row.pauseAfterSubmit -> "Stopping…"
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
